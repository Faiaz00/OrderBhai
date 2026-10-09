package com.orderbhai.platform;

import com.orderbhai.common.ApiException;
import com.orderbhai.common.TenantService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@Validated
@RequestMapping("/api/v1")
public class PlatformController {
    private final JdbcTemplate jdbc;
    private final TenantService tenants;
    private final SharedRiskService sharedRisk;
    private final NotificationService notifications;
    private final List<String> adminEmails;
    private final SecureRandom secureRandom = new SecureRandom();

    public PlatformController(JdbcTemplate jdbc, TenantService tenants, SharedRiskService sharedRisk,
                              NotificationService notifications,
                              @Value("${app.admin.emails:}") String adminEmails) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.sharedRisk = sharedRisk;
        this.notifications = notifications;
        this.adminEmails = adminEmails.isBlank() ? List.of() : List.of(adminEmails.split(",")).stream().map(String::trim).toList();
    }

    @GetMapping("/team")
    public List<Map<String, Object>> team(@AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.queryForList("""
                select u.id, u.email, u.display_name, sm.role, sm.created_at
                from shop_members sm join users u on u.id = sm.user_id
                where sm.shop_id = ? order by sm.created_at
                """, shopId);
    }

    @PostMapping("/team/invites")
    @Transactional
    public Map<String, Object> invite(@AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
                                      @Valid @RequestBody InviteRequest request) {
        UUID ownerId = requireOwner(jwt, shopId);
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        Boolean memberExists = jdbc.queryForObject("""
                select exists(select 1 from shop_members sm join users u on u.id = sm.user_id
                              where sm.shop_id = ? and lower(u.email) = ?)
                    or exists(select 1 from shop_invites
                              where shop_id = ? and lower(email) = ? and accepted_at is null and expires_at > now())
                """, Boolean.class, shopId, email, shopId, email);
        if (Boolean.TRUE.equals(memberExists)) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_INVITED", "This person is already a member or has a pending invitation");
        }
        Integer seatLimit = jdbc.query("""
                select p.seat_limit from subscriptions s join plans p on p.code = s.plan_code
                where s.shop_id = ? and s.status in ('ACTIVE', 'PAST_DUE')
                order by s.created_at desc limit 1
                """, rs -> rs.next() ? rs.getObject(1, Integer.class) : null, shopId);
        int effectiveSeatLimit = seatLimit == null ? 1 : seatLimit;
        int reservedSeats = jdbc.queryForObject("""
                select (select count(*) from shop_members where shop_id = ?)
                     + (select count(*) from shop_invites where shop_id = ? and accepted_at is null and expires_at > now())
                """, Integer.class, shopId, shopId);
        if (reservedSeats >= effectiveSeatLimit) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SEAT_LIMIT_REACHED", "The current plan has no free staff seats");
        }
        String token = randomToken();
        UUID inviteId = UUID.randomUUID();
        jdbc.update("""
                insert into shop_invites(id, shop_id, email, role, token_hash, invited_by, expires_at)
                values (?, ?, ?, 'STAFF', ?, ?, now() + interval '7 days')
                """, inviteId, shopId, email, sha256(token), ownerId);
        String inviteUrl = notifications.inviteUrl(token);
        if (notifications.isConfigured()) {
            notifications.send(email, "Join your team on OrderBhai",
                    "You have been invited to join a shop workspace. Sign in with this email and accept the invite:\n"
                            + inviteUrl + "\nThis invitation expires in 7 days.");
        }
        return Map.of("id", inviteId, "email", email, "role", "STAFF",
                "expiresAt", Instant.now().plusSeconds(7 * 86400),
                "acceptUrl", inviteUrl,
                "notice", notifications.isConfigured() ? "Invitation email sent."
                        : "Email is not configured; provide this link securely to the invitee.");
    }

    @PostMapping("/team/invites/accept")
    @Transactional
    public Map<String, Object> acceptInvite(@AuthenticationPrincipal Jwt jwt, @RequestParam String token) {
        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "EMAIL_REQUIRED", "An email address is required");
        }
        List<Map<String, Object>> found = jdbc.queryForList("""
                select id, shop_id, email from shop_invites
                where token_hash = ? and accepted_at is null and expires_at > now()
                """, sha256(token));
        if (found.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "INVITE_INVALID", "This invitation is invalid or expired");
        }
        Map<String, Object> invite = found.getFirst();
        if (!email.equalsIgnoreCase((String) invite.get("email"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "INVITE_EMAIL_MISMATCH",
                    "Sign in using the email address that received the invitation");
        }
        jdbc.update("""
                insert into users(firebase_uid, email, display_name) values (?, ?, ?)
                on conflict(firebase_uid) do update set email = excluded.email, updated_at = now()
                """, jwt.getSubject(), email, jwt.getClaimAsString("name"));
        UUID userId = jdbc.queryForObject("select id from users where firebase_uid = ?", UUID.class, jwt.getSubject());
        UUID shopId = (UUID) invite.get("shop_id");
        jdbc.update("""
                insert into shop_members(shop_id, user_id, role) values (?, ?, 'STAFF')
                on conflict(shop_id, user_id) do update set role = 'STAFF'
                """, shopId, userId);
        jdbc.update("update shop_invites set accepted_at = now() where id = ?", invite.get("id"));
        return Map.of("shopId", shopId, "role", "STAFF");
    }

    @DeleteMapping("/team/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
                             @PathVariable UUID userId) {
        requireOwner(jwt, shopId);
        if (userId.equals(currentUserId(jwt))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CANNOT_REMOVE_SELF", "An owner cannot remove their own membership");
        }
        if (jdbc.update("delete from shop_members where shop_id = ? and user_id = ? and role = 'STAFF'",
                shopId, userId) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "MEMBER_NOT_FOUND", "Staff member not found");
        }
    }

    @GetMapping("/products/{productId}/variants")
    public List<Map<String, Object>> variants(@AuthenticationPrincipal Jwt jwt,
                                               @RequestHeader("X-Shop-Id") UUID shopId,
                                               @PathVariable UUID productId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.queryForList("""
                select id, product_id, size, color, sku, stock from product_variants
                where shop_id = ? and product_id = ? order by created_at
                """, shopId, productId);
    }

    @GetMapping("/products/variants")
    public List<Map<String, Object>> allVariants(@AuthenticationPrincipal Jwt jwt,
                                                 @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.queryForList("""
                select id, product_id, size, color, sku, stock from product_variants
                where shop_id = ? order by product_id, size, color
                """, shopId);
    }

    @PostMapping("/products/{productId}/variants")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addVariant(@AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader("X-Shop-Id") UUID shopId,
                                          @PathVariable UUID productId,
                                          @Valid @RequestBody VariantRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Boolean productExists = jdbc.queryForObject(
                "select exists(select 1 from products where id = ? and shop_id = ? and deleted_at is null)",
                Boolean.class, productId, shopId);
        if (!Boolean.TRUE.equals(productExists)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND", "Product not found");
        }
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into product_variants(id, shop_id, product_id, size, color, sku, stock)
                values (?, ?, ?, ?, ?, ?, ?)
                """, id, shopId, productId, blankToNull(request.size()), blankToNull(request.color()),
                blankToNull(request.sku()), request.stock());
        return jdbc.queryForMap("select id, product_id, size, color, sku, stock from product_variants where id = ?", id);
    }

    @PatchMapping("/products/variants/{variantId}/stock")
    public Map<String, Object> updateVariantStock(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestHeader("X-Shop-Id") UUID shopId,
                                                  @PathVariable UUID variantId,
                                                  @Valid @RequestBody StockRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (jdbc.update("update product_variants set stock = ? where id = ? and shop_id = ?",
                request.stock(), variantId, shopId) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "VARIANT_NOT_FOUND", "Variant not found");
        }
        return jdbc.queryForMap("select id, product_id, size, color, sku, stock from product_variants where id = ?", variantId);
    }

    @PostMapping("/orders/bulk-status")
    @Transactional
    public Map<String, Object> bulkStatus(@AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader("X-Shop-Id") UUID shopId,
                                          @Valid @RequestBody BulkStatusRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (request.orderIds().size() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BULK_LIMIT", "Bulk updates support at most 100 orders");
        }
        if (request.orderIds().stream().anyMatch(java.util.Objects::isNull)
                || request.orderIds().stream().distinct().count() != request.orderIds().size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_IDS",
                    "Order IDs must be present and unique");
        }
        String requestedStatus = request.status().toUpperCase(Locale.ROOT);
        if (!List.of("PENDING", "CONFIRMED", "SHIPPED", "DELIVERED", "RETURNED", "CANCELLED")
                .contains(requestedStatus)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Unknown order status");
        }
        int updated = 0;
        for (UUID id : request.orderIds()) {
            String current = jdbc.query("""
                    select status from orders where id = ? and shop_id = ? for update
                    """, rs -> rs.next() ? rs.getString(1) : null, id, shopId);
            if (current == null) {
                throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "An order was not found in this shop");
            }
            if (!com.orderbhai.order.OrderBusinessRules.allowedTransition(current, requestedStatus)) {
                throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATUS_TRANSITION",
                        "At least one selected order cannot move from " + current + " to " + requestedStatus);
            }
            String next = requestedStatus;
            if (next.equals("CONFIRMED")) adjustStock(id, shopId, false);
            else if (next.equals("RETURNED") || (next.equals("CANCELLED") && current.equals("CONFIRMED"))) {
                adjustStock(id, shopId, true);
            }
            jdbc.update("update orders set status = ?, updated_at = now() where id = ? and shop_id = ?",
                    next, id, shopId);
            jdbc.update("insert into order_status_history(order_id, old_status, new_status, changed_by) values (?, ?, ?, ?)",
                    id, current, next, currentUserId(jwt));
            sharedRisk.recordOutcome(shopId, id, next);
            updated++;
        }
        return Map.of("updated", updated);
    }

    @GetMapping(value = "/orders/export.csv", produces = "text/csv")
    public String exportOrders(@AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select o.id, o.status, c.name customer, c.phone, o.subtotal_paisa, o.discount_paisa,
                       o.delivery_charge_paisa, o.payment_method, o.created_at
                from orders o join customers c on c.id = o.customer_id
                where o.shop_id = ? order by o.created_at desc
                """, shopId);
        StringBuilder csv = new StringBuilder("id,status,customer,phone,subtotal_paisa,discount_paisa,delivery_charge_paisa,payment_method,created_at\n");
        for (Map<String, Object> row : rows) {
            csv.append(csvCell(row.get("id"))).append(',')
                    .append(csvCell(row.get("status"))).append(',')
                    .append(csvCell(row.get("customer"))).append(',')
                    .append(csvCell(row.get("phone"))).append(',')
                    .append(csvCell(row.get("subtotal_paisa"))).append(',')
                    .append(csvCell(row.get("discount_paisa"))).append(',')
                    .append(csvCell(row.get("delivery_charge_paisa"))).append(',')
                    .append(csvCell(row.get("payment_method"))).append(',')
                    .append(csvCell(row.get("created_at"))).append("\r\n");
        }
        return csv.toString();
    }

    @GetMapping("/customers/{customerId}/notes")
    public Map<String, Object> getCustomerNotes(@AuthenticationPrincipal Jwt jwt,
                                                @RequestHeader("X-Shop-Id") UUID shopId,
                                                @PathVariable UUID customerId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Map<String, Object> customer = jdbc.query("""
                select id, notes, blocked from customers where id = ? and shop_id = ?
                """, rs -> rs.next() ? Map.of("id", rs.getObject("id"),
                "notes", rs.getString("notes") == null ? "" : rs.getString("notes"),
                "blocked", rs.getBoolean("blocked")) : null, customerId, shopId);
        if (customer == null) throw notFound("CUSTOMER_NOT_FOUND", "Customer not found");
        return customer;
    }

    @PutMapping("/customers/{customerId}/notes")
    public Map<String, Object> customerNotes(@AuthenticationPrincipal Jwt jwt,
                                             @RequestHeader("X-Shop-Id") UUID shopId,
                                             @PathVariable UUID customerId,
                                             @Valid @RequestBody NotesRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (jdbc.update("update customers set notes = ?, updated_at = now() where id = ? and shop_id = ?",
                blankToNull(request.notes()), customerId, shopId) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found");
        }
        return jdbc.queryForMap("select id, coalesce(notes, '') notes, blocked from customers where id = ? and shop_id = ?",
                customerId, shopId);
    }

    @PatchMapping("/customers/{customerId}/block")
    public Map<String, Object> blockCustomer(@AuthenticationPrincipal Jwt jwt,
                                             @RequestHeader("X-Shop-Id") UUID shopId,
                                             @PathVariable UUID customerId,
                                             @RequestBody BlockRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (jdbc.update("update customers set blocked = ?, updated_at = now() where id = ? and shop_id = ?",
                request.blocked(), customerId, shopId) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer not found");
        }
        return Map.of("id", customerId, "blocked", request.blocked());
    }

    @GetMapping("/customers/{customerId}/shared-risk")
    public Map<String, Object> sharedRisk(@AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader("X-Shop-Id") UUID shopId,
                                          @PathVariable UUID customerId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Map<String, Object> profile = sharedRisk.profile(shopId, customerId);
        if (profile == null) throw notFound("CUSTOMER_NOT_FOUND", "Customer not found");
        return profile;
    }

    @PatchMapping("/customers/{customerId}/shared-risk-opt-out")
    public Map<String, Object> sharedRiskOptOut(@AuthenticationPrincipal Jwt jwt,
                                                @RequestHeader("X-Shop-Id") UUID shopId,
                                                @PathVariable UUID customerId,
                                                @RequestBody ToggleRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (!sharedRisk.setOptOut(shopId, customerId, request.enabled())) {
            throw notFound("CUSTOMER_NOT_FOUND", "Customer not found");
        }
        return Map.of("optedOut", request.enabled());
    }

    @PutMapping("/settings/risk-pool")
    public Map<String, Object> riskPoolSetting(@AuthenticationPrincipal Jwt jwt,
                                               @RequestHeader("X-Shop-Id") UUID shopId,
                                               @RequestBody ToggleRequest request) {
        requireOwner(jwt, shopId);
        jdbc.update("""
                insert into shop_settings(shop_id, shared_risk_enabled, updated_at) values (?, ?, now())
                on conflict(shop_id) do update set shared_risk_enabled = excluded.shared_risk_enabled,
                                                    updated_at = now()
                """, shopId, request.enabled());
        if (!request.enabled()) jdbc.update("delete from shared_risk_outcomes where shop_id = ?", shopId);
        return Map.of("enabled", request.enabled());
    }

    @GetMapping("/settings")
    public Map<String, Object> settings(@AuthenticationPrincipal Jwt jwt,
                                        @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.query("""
                select shared_risk_enabled, daily_summary_enabled
                from shop_settings where shop_id = ?
                """, rs -> rs.next()
                ? Map.of("sharedRiskEnabled", rs.getBoolean("shared_risk_enabled"),
                        "dailySummaryEnabled", rs.getBoolean("daily_summary_enabled"),
                        "sharedRiskConfigured", sharedRisk.isConfigured())
                : Map.of("sharedRiskEnabled", true, "dailySummaryEnabled", true,
                        "sharedRiskConfigured", sharedRisk.isConfigured()), shopId);
    }

    @GetMapping("/ad-spend")
    public List<Map<String, Object>> adSpend(@AuthenticationPrincipal Jwt jwt,
                                              @RequestHeader("X-Shop-Id") UUID shopId,
                                              @RequestParam(defaultValue = "30") @Min(1) Integer days) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (days > 365) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "Range cannot exceed 365 days");
        return jdbc.queryForList("""
                select id, amount_paisa, spent_on, platform, notes
                from ad_spend where shop_id = ? and spent_on >= current_date - ?
                order by spent_on desc, created_at desc
                """, shopId, days);
    }

    @PostMapping("/ad-spend")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addAdSpend(@AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader("X-Shop-Id") UUID shopId,
                                          @Valid @RequestBody AdSpendRequest request) {
        UUID userId = currentUserId(jwt);
        tenants.requireShop(jwt.getSubject(), shopId);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into ad_spend(id, shop_id, amount_paisa, spent_on, platform, notes, created_by)
                values (?, ?, ?, ?, ?, ?, ?)
                """, id, shopId, request.amountPaisa(), request.spentOn(), request.platform().trim(),
                blankToNull(request.notes()), userId);
        return jdbc.queryForMap("select id, amount_paisa, spent_on, platform, notes from ad_spend where id = ?", id);
    }

    @GetMapping("/reports/net-profit")
    public Map<String, Object> netProfit(@AuthenticationPrincipal Jwt jwt,
                                         @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Map<String, Object> orderProfit = jdbc.queryForMap("""
                select coalesce(sum(case
                    when o.status = 'RETURNED' then -o.delivery_cost_paisa - o.return_shipping_paisa
                    when o.status = 'CANCELLED' then 0
                    else coalesce(items.margin_paisa, 0) - o.discount_paisa - o.delivery_cost_paisa
                    end), 0) profit_paisa
                from orders o
                left join lateral (
                    select sum(oi.quantity * (oi.unit_price_paisa - oi.cost_price_paisa)) margin_paisa
                    from order_items oi where oi.order_id = o.id
                ) items on true
                where o.shop_id = ?
                """, shopId);
        Long ads = jdbc.queryForObject("select coalesce(sum(amount_paisa), 0) from ad_spend where shop_id = ?",
                Long.class, shopId);
        long profit = ((Number) orderProfit.get("profit_paisa")).longValue();
        long adSpendPaisa = ads == null ? 0 : ads;
        return Map.of("orderProfitPaisa", profit, "adSpendPaisa", adSpendPaisa,
                "netProfitPaisa", profit - adSpendPaisa);
    }

    @GetMapping("/billing/plans")
    public List<Map<String, Object>> plans() {
        return jdbc.queryForList("""
                select code, name, monthly_order_limit, monthly_price_paisa, seat_limit
                from plans where active = true order by monthly_price_paisa
                """);
    }

    @GetMapping("/billing/subscription")
    public Map<String, Object> subscription(@AuthenticationPrincipal Jwt jwt,
                                            @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.query("""
                select s.id, s.plan_code, p.name plan_name, s.status, s.starts_at, s.renews_at, s.grace_until
                from subscriptions s join plans p on p.code = s.plan_code
                where s.shop_id = ? and s.status = 'ACTIVE'
                order by s.created_at desc limit 1
                """, rs -> rs.next() ? Map.of("id", rs.getObject("id"), "planCode", rs.getString("plan_code"),
                "planName", rs.getString("plan_name"), "status", rs.getString("status"),
                "startsAt", rs.getTimestamp("starts_at").toInstant().toString(),
                "renewsAt", rs.getTimestamp("renews_at") == null ? "" : rs.getTimestamp("renews_at").toInstant().toString(),
                "graceUntil", rs.getTimestamp("grace_until") == null ? "" : rs.getTimestamp("grace_until").toInstant().toString())
                : Map.of("planCode", "FREE", "status", "ACTIVE"), shopId);
    }

    @PostMapping("/billing/payment-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> paymentRequest(@AuthenticationPrincipal Jwt jwt,
                                              @RequestHeader("X-Shop-Id") UUID shopId,
                                              @Valid @RequestBody PaymentRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Boolean planExists = jdbc.queryForObject("select exists(select 1 from plans where code = ? and active)",
                Boolean.class, request.planCode().toUpperCase());
        if (!Boolean.TRUE.equals(planExists)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLAN_NOT_FOUND", "Choose an available plan");
        }
        UUID paymentId = UUID.randomUUID();
        jdbc.update("""
                insert into payment_records(id, shop_id, gateway, amount_paisa, status, reference)
                values (?, ?, ?, ?, 'PENDING', ?)
                """, paymentId, shopId, request.gateway().toUpperCase(),
                request.amountPaisa(), blankToNull(request.reference()));
        return Map.of("id", paymentId, "status", "PENDING",
                "message", "Payment provider credentials are required before online checkout can be enabled.");
    }

    @GetMapping("/admin/shops")
    public List<Map<String, Object>> adminShops(@AuthenticationPrincipal Jwt jwt) {
        requireAdmin(jwt);
        return jdbc.queryForList("""
                select s.id, s.name, s.created_at, (s.deleted_at is not null) suspended,
                       coalesce(sub.plan_code, 'FREE') plan,
                       coalesce(sub.status, 'ACTIVE') subscription_status,
                       (select count(*) from orders o where o.shop_id = s.id) order_count
                from shops s left join subscriptions sub on sub.shop_id = s.id and sub.status = 'ACTIVE'
                order by s.created_at desc
                """);
    }

    @PostMapping("/admin/shops/{shopId}/activate-plan")
    @Transactional
    public Map<String, Object> activatePlan(@AuthenticationPrincipal Jwt jwt,
                                            @PathVariable UUID shopId,
                                            @Valid @RequestBody ActivatePlanRequest request) {
        UUID adminId = requireAdmin(jwt);
        Boolean exists = jdbc.queryForObject("select exists(select 1 from shops where id = ? and deleted_at is null)",
                Boolean.class, shopId);
        if (!Boolean.TRUE.equals(exists)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SHOP_NOT_FOUND", "Shop not found");
        }
        Boolean planExists = jdbc.queryForObject("select exists(select 1 from plans where code = ? and active)",
                Boolean.class, request.planCode().toUpperCase());
        if (!Boolean.TRUE.equals(planExists)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PLAN_NOT_FOUND", "Choose an available plan");
        }
        jdbc.update("update subscriptions set status = 'CANCELLED' where shop_id = ? and status = 'ACTIVE'", shopId);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into subscriptions(id, shop_id, plan_code, status, starts_at, renews_at, activated_by)
                values (?, ?, ?, 'ACTIVE', now(), now() + (? * interval '1 month'), ?)
                """, id, shopId, request.planCode().toUpperCase(), request.months(), adminId);
        jdbc.update("""
                update payment_records set status = 'PAID', updated_at = now()
                where shop_id = ? and status = 'PENDING' and reference = ?
                """, shopId, request.paymentReference());
        return Map.of("subscriptionId", id, "shopId", shopId, "planCode", request.planCode().toUpperCase());
    }

    @PostMapping("/admin/shops/{shopId}/suspend")
    public Map<String, Object> suspendShop(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID shopId,
                                           @RequestBody SuspendRequest request) {
        UUID adminId = requireAdmin(jwt);
        if (jdbc.update("""
                update shops set deleted_at = ?
                where id = ? and (deleted_at is null or ? = false)
                """, request.suspended() ? Instant.now() : null, shopId, request.suspended()) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "SHOP_NOT_FOUND", "Shop not found");
        }
        jdbc.update("""
                insert into audit_logs(shop_id, actor_user_id, action, entity_type, entity_id, details)
                values (?, ?, ?, 'SHOP', ?, jsonb_build_object('suspended', ?))
                """, shopId, adminId, request.suspended() ? "SHOP_SUSPENDED" : "SHOP_RESTORED",
                shopId, request.suspended());
        return Map.of("shopId", shopId, "suspended", request.suspended());
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@AuthenticationPrincipal Jwt jwt,
                                           @RequestHeader("X-Shop-Id") UUID shopId) {
        requireOwner(jwt, shopId);
        return jdbc.queryForList("""
                select id, action, entity_type, entity_id, details, created_at
                from audit_logs where shop_id = ? order by created_at desc limit 500
                """, shopId);
    }

    @GetMapping("/data/export")
    @Transactional(readOnly = true)
    public Map<String, Object> exportData(@AuthenticationPrincipal Jwt jwt,
                                          @RequestHeader("X-Shop-Id") UUID shopId) {
        requireOwner(jwt, shopId);
        return Map.of(
                "shop", jdbc.queryForMap("select id, name, created_at from shops where id = ?", shopId),
                "products", jdbc.queryForList("select * from products where shop_id = ?", shopId),
                "customers", jdbc.queryForList("select * from customers where shop_id = ?", shopId),
                "orders", jdbc.queryForList("select * from orders where shop_id = ?", shopId),
                "orderItems", jdbc.queryForList("""
                        select oi.* from order_items oi join orders o on o.id = oi.order_id where o.shop_id = ?
                        """, shopId),
                "adSpend", jdbc.queryForList("select * from ad_spend where shop_id = ?", shopId));
    }

    @DeleteMapping("/data/account")
    @Transactional
    public Map<String, Object> deleteAccount(@AuthenticationPrincipal Jwt jwt,
                                             @RequestHeader("X-Shop-Id") UUID shopId,
                                             @RequestParam String confirmShopName) {
        UUID ownerId = requireOwner(jwt, shopId);
        String actualName = jdbc.query("select name from shops where id = ? and deleted_at is null",
                rs -> rs.next() ? rs.getString(1) : null, shopId);
        if (actualName == null || !actualName.equals(confirmShopName)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CONFIRMATION_MISMATCH",
                    "Provide the exact shop name to confirm account deletion");
        }
        jdbc.update("insert into audit_logs(shop_id, actor_user_id, action, entity_type, entity_id) values (?, ?, 'ACCOUNT_DELETED', 'SHOP', ?)",
                shopId, ownerId, shopId);
        jdbc.update("delete from renewal_reminders where subscription_id in (select id from subscriptions where shop_id = ?)", shopId);
        jdbc.update("delete from payment_records where shop_id = ?", shopId);
        jdbc.update("delete from subscriptions where shop_id = ?", shopId);
        jdbc.update("delete from shop_invites where shop_id = ?", shopId);
        jdbc.update("delete from courier_integrations where shop_id = ?", shopId);
        jdbc.update("delete from feedback_items where shop_id = ?", shopId);
        jdbc.update("delete from shared_risk_outcomes where shop_id = ?", shopId);
        jdbc.update("delete from ad_spend where shop_id = ?", shopId);
        jdbc.update("delete from ai_usage where shop_id = ?", shopId);
        jdbc.update("delete from notification_log where shop_id = ?", shopId);
        jdbc.update("delete from order_status_history where order_id in (select id from orders where shop_id = ?)", shopId);
        jdbc.update("delete from order_items where order_id in (select id from orders where shop_id = ?)", shopId);
        jdbc.update("delete from product_variants where shop_id = ?", shopId);
        jdbc.update("delete from orders where shop_id = ?", shopId);
        jdbc.update("delete from customers where shop_id = ?", shopId);
        jdbc.update("delete from products where shop_id = ?", shopId);
        jdbc.update("delete from shop_settings where shop_id = ?", shopId);
        jdbc.update("delete from audit_logs where shop_id = ?", shopId);
        jdbc.update("delete from shop_members where shop_id = ?", shopId);
        jdbc.update("delete from shops where id = ?", shopId);
        jdbc.update("delete from platform_admins where user_id = ?", ownerId);
        jdbc.update("""
                update users set firebase_uid = concat('deleted:', id), email = null,
                                 display_name = null, updated_at = now()
                where id = ? and not exists (select 1 from shop_members where user_id = ?)
                """, ownerId, ownerId);
        return Map.of("deleted", true);
    }

    @GetMapping("/reports/trends")
    public Map<String, Object> trends(@AuthenticationPrincipal Jwt jwt,
                                      @RequestHeader("X-Shop-Id") UUID shopId,
                                      @RequestParam(defaultValue = "90") @Min(1) Integer days) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (days > 365) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "Trend range cannot exceed 365 days");
        }
        return Map.of(
                "topProducts", jdbc.queryForList("""
                        select oi.product_name, sum(oi.quantity) units, sum(oi.quantity * oi.unit_price_paisa) revenue_paisa
                        from order_items oi join orders o on o.id = oi.order_id
                        where o.shop_id = ? and o.created_at >= now() - (? * interval '1 day')
                          and o.status not in ('CANCELLED', 'RETURNED')
                        group by oi.product_name order by units desc limit 10
                        """, shopId, days),
                "repeatCustomers", jdbc.queryForList("""
                        select c.id, c.name, c.phone, count(o.id) orders
                        from customers c join orders o on o.customer_id = c.id
                        where c.shop_id = ? and o.created_at >= now() - (? * interval '1 day')
                        group by c.id having count(o.id) > 1 order by orders desc limit 20
                        """, shopId, days),
                "returnsByMonth", jdbc.queryForList("""
                        select date_trunc('month', created_at) month_start,
                               count(*) filter (where status = 'RETURNED') returned,
                               count(*) filter (where status in ('DELIVERED', 'RETURNED')) completed
                        from orders where shop_id = ? and created_at >= now() - (? * interval '1 day')
                        group by 1 order by 1
                        """, shopId, days));
    }

    @PutMapping("/settings/daily-summary")
    public Map<String, Object> dailySummarySetting(@AuthenticationPrincipal Jwt jwt,
                                                   @RequestHeader("X-Shop-Id") UUID shopId,
                                                   @RequestBody ToggleRequest request) {
        requireOwner(jwt, shopId);
        jdbc.update("""
                insert into shop_settings(shop_id, daily_summary_enabled, updated_at) values (?, ?, now())
                on conflict(shop_id) do update set daily_summary_enabled = excluded.daily_summary_enabled,
                                                  updated_at = now()
                """, shopId, request.enabled());
        return Map.of("enabled", request.enabled());
    }

    @PostMapping("/courier-integrations")
    public Map<String, Object> courierIntegration(@AuthenticationPrincipal Jwt jwt,
                                                  @RequestHeader("X-Shop-Id") UUID shopId,
                                                  @Valid @RequestBody CourierRequest request) {
        requireOwner(jwt, shopId);
        jdbc.update("""
                insert into courier_integrations(shop_id, provider, enabled, configuration)
                values (?, ?, false, cast(? as jsonb))
                on conflict(shop_id, provider) do update set configuration = excluded.configuration
                """, shopId, request.provider(), request.configurationJson() == null ? "{}" : request.configurationJson());
        return Map.of("provider", request.provider(), "enabled", false,
                "message", "Courier credentials/API integration are not configured. Provider is saved for pilot evaluation.");
    }

    @GetMapping("/courier-integrations")
    public List<Map<String, Object>> couriers(@AuthenticationPrincipal Jwt jwt,
                                              @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return jdbc.queryForList("select id, provider, enabled from courier_integrations where shop_id = ? order by provider", shopId);
    }

    @PostMapping("/feedback")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> feedback(@AuthenticationPrincipal Jwt jwt,
                                        @RequestHeader("X-Shop-Id") UUID shopId,
                                        @Valid @RequestBody FeedbackRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        UUID id = UUID.randomUUID();
        jdbc.update("insert into feedback_items(id, shop_id, category, description) values (?, ?, ?, ?)",
                id, shopId, request.category(), request.description().trim());
        return Map.of("id", id, "status", "OPEN");
    }

    @GetMapping("/legal/terms")
    public Map<String, String> terms() {
        return Map.of("status", "DRAFT", "title", "Terms of Service",
                "text", "Draft placeholder. Have this document reviewed by a local legal adviser before launch.");
    }

    @GetMapping("/legal/privacy")
    public Map<String, String> privacy() {
        return Map.of("status", "DRAFT", "title", "Privacy Policy",
                "text", "Draft placeholder. Have this document reviewed by a local legal adviser before launch.");
    }

    private UUID requireOwner(Jwt jwt, UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Boolean owner = jdbc.queryForObject("""
                select exists(select 1 from shop_members sm join users u on u.id = sm.user_id
                              where sm.shop_id = ? and u.firebase_uid = ? and sm.role = 'OWNER')
                """, Boolean.class, shopId, jwt.getSubject());
        if (!Boolean.TRUE.equals(owner)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Only a shop owner can perform this action");
        }
        return currentUserId(jwt);
    }

    private UUID currentUserId(Jwt jwt) {
        UUID id = jdbc.query("select id from users where firebase_uid = ?",
                rs -> rs.next() ? rs.getObject(1, UUID.class) : null, jwt.getSubject());
        if (id == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "USER_NOT_REGISTERED", "Create a session before continuing");
        }
        return id;
    }

    private void adjustStock(UUID orderId, UUID shopId, boolean restore) {
        List<Map<String, Object>> items = jdbc.queryForList("""
                select product_id, sum(quantity)::integer quantity from order_items
                where order_id = ? and product_id is not null group by product_id order by product_id
                """, orderId);
        for (Map<String, Object> item : items) {
            UUID productId = (UUID) item.get("product_id");
            int quantity = ((Number) item.get("quantity")).intValue();
            Integer stock = jdbc.query("""
                    select stock from products where id = ? and shop_id = ? for update
                    """, rs -> rs.next() ? rs.getInt(1) : null, productId, shopId);
            if (stock == null) {
                throw new ApiException(HttpStatus.CONFLICT, "PRODUCT_UNAVAILABLE",
                        "An order product is no longer available in this shop");
            }
            if (!restore && stock < quantity) {
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                        "An order product does not have enough stock");
            }
            jdbc.update("update products set stock = ?, updated_at = now() where id = ? and shop_id = ?",
                    restore ? stock + quantity : stock - quantity, productId, shopId);
        }
        List<Map<String, Object>> variants = jdbc.queryForList("""
                select variant_id, sum(quantity)::integer quantity from order_items
                where order_id = ? and variant_id is not null group by variant_id order by variant_id
                """, orderId);
        for (Map<String, Object> item : variants) {
            UUID variantId = (UUID) item.get("variant_id");
            int quantity = ((Number) item.get("quantity")).intValue();
            Integer stock = jdbc.query("""
                    select stock from product_variants where id = ? and shop_id = ? for update
                    """, rs -> rs.next() ? rs.getInt(1) : null, variantId, shopId);
            if (stock == null) {
                throw new ApiException(HttpStatus.CONFLICT, "VARIANT_UNAVAILABLE",
                        "An order variant is no longer available in this shop");
            }
            if (!restore && stock < quantity) {
                throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_VARIANT_STOCK",
                        "An order variant does not have enough stock");
            }
            jdbc.update("update product_variants set stock = ? where id = ? and shop_id = ?",
                    restore ? stock + quantity : stock - quantity, variantId, shopId);
        }
    }

    private UUID requireAdmin(Jwt jwt) {
        UUID userId = currentUserId(jwt);
        String email = jwt.getClaimAsString("email");
        Boolean isAdmin = jdbc.queryForObject("select exists(select 1 from platform_admins where user_id = ?)",
                Boolean.class, userId);
        if (!Boolean.TRUE.equals(isAdmin) && (email == null || !adminEmails.contains(email))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED", "Platform administrator access is required");
        }
        return userId;
    }

    private static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message);
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String csvCell(Object value) {
        String text = value == null ? "" : value.toString();
        String significant = text.stripLeading();
        if (!significant.isEmpty() && "=+-@".indexOf(significant.charAt(0)) >= 0) {
            text = "'" + text;
        }
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    public record InviteRequest(@NotBlank @Email @Size(max = 320) String email) {}
    public record VariantRequest(@Size(max = 60) String size, @Size(max = 60) String color,
                                 @Size(max = 80) String sku, @NotNull @Min(0) Integer stock) {}
    public record StockRequest(@NotNull @Min(0) Integer stock) {}
    public record BulkStatusRequest(@NotNull @Size(min = 1, max = 100) List<UUID> orderIds,
                                    @NotBlank String status) {}
    public record NotesRequest(@Size(max = 10000) String notes) {}
    public record AdSpendRequest(@NotNull @Min(0) Long amountPaisa,
                                 @NotNull java.time.LocalDate spentOn,
                                 @NotBlank @Size(max = 80) String platform,
                                 @Size(max = 1000) String notes) {}
    public record BlockRequest(boolean blocked) {}
    public record ToggleRequest(boolean enabled) {}
    public record PaymentRequest(@NotBlank String planCode, @NotBlank String gateway,
                                 @NotNull @Min(1) Long amountPaisa, @Size(max = 200) String reference) {}
    public record ActivatePlanRequest(@NotBlank String planCode, @NotNull @Min(1) @jakarta.validation.constraints.Max(36) Integer months,
                                      @Size(max = 200) String paymentReference) {}
    public record SuspendRequest(boolean suspended) {}
    public record CourierRequest(@NotBlank @Size(max = 80) String provider,
                                 @Size(max = 5000) String configurationJson) {}
    public record FeedbackRequest(@NotBlank @Size(max = 80) String category,
                                  @NotBlank @Size(max = 5000) String description) {}
}
