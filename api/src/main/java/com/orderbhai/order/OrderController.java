package com.orderbhai.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.orderbhai.common.ApiException;
import com.orderbhai.common.TenantService;
import com.orderbhai.customer.PhoneNumber;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class OrderController {
    private static final Logger logger = LoggerFactory.getLogger(OrderController.class);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Dhaka");
    private static final Set<String> STATUSES =
            Set.of("PENDING", "CONFIRMED", "SHIPPED", "DELIVERED", "RETURNED", "CANCELLED");
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_CHAT_LENGTH = 8_000;
    private static final int MAX_ITEM_QUANTITY = 10_000;
    private static final long MAX_ITEM_PRICE_PAISA = 1_000_000_000L;
    private static final long MONTHLY_AI_LIMIT = 100;
    private static final long HOURLY_AI_LIMIT = 10;

    private final JdbcTemplate jdbc;
    private final TenantService tenants;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String llmEndpoint;
    private final String llmApiKey;
    private final String llmModel;

    public OrderController(
            JdbcTemplate jdbc, TenantService tenants, RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${app.llm.endpoint:}") String llmEndpoint,
            @Value("${app.llm.api-key:}") String llmApiKey,
            @Value("${app.llm.model:}") String llmModel) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(15));
        this.restClient = restClientBuilder.requestFactory(requestFactory).build();
        this.objectMapper = objectMapper;
        this.llmEndpoint = llmEndpoint;
        this.llmApiKey = llmApiKey;
        this.llmModel = llmModel;
    }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> createOrder(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @Valid @RequestBody CreateOrderRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        lockShop("orders:" + shopId);
        enforceOrderLimit(shopId);
        String phone = PhoneNumber.normalize(request.customer().phone());
        jdbc.update("""
                insert into customers(shop_id, name, phone, address) values (?, ?, ?, ?)
                on conflict(shop_id, phone) do update
                  set name = excluded.name, address = excluded.address, updated_at = now()
                """, shopId, request.customer().name().trim(), phone, blankToNull(request.customer().address()));
        UUID customerId = jdbc.queryForObject(
                "select id from customers where shop_id = ? and phone = ?", UUID.class, shopId, phone);

        long subtotal = 0;
        List<ResolvedItem> resolvedItems = new ArrayList<>();
        for (OrderItemRequest item : request.items()) {
            if (item.productId() == null) {
                String name = requireText(item.name(), "Unmatched items need a name");
                long unitPrice = requireNonNegative(item.unitPricePaisa(), "Unmatched items need a price");
                long costPrice = item.costPricePaisa() == null ? 0 : requireNonNegative(item.costPricePaisa(), "Cost must not be negative");
                resolvedItems.add(new ResolvedItem(null, name, item.quantity(), unitPrice, costPrice));
            } else {
                Map<String, Object> product = jdbc.query("""
                                select id, name, selling_price_paisa, cost_price_paisa
                                from products where id = ? and shop_id = ? and deleted_at is null
                                """,
                        rs -> rs.next() ? Map.of(
                                "id", rs.getObject("id", UUID.class),
                                "name", rs.getString("name"),
                                "selling", rs.getLong("selling_price_paisa"),
                                "cost", rs.getLong("cost_price_paisa")) : null,
                        item.productId(), shopId);
                if (product == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PRODUCT", "An order product is unavailable");
                }
                resolvedItems.add(new ResolvedItem((UUID) product.get("id"), (String) product.get("name"),
                        item.quantity(), (Long) product.get("selling"), (Long) product.get("cost")));
            }
            subtotal = Math.addExact(subtotal, Math.multiplyExact(
                    resolvedItems.getLast().unitPricePaisa(), resolvedItems.getLast().quantity()));
        }
        long discount = request.discountPaisa() == null ? 0 : requireNonNegative(request.discountPaisa(), "Discount must not be negative");
        long deliveryCharge = request.deliveryChargePaisa() == null ? 0
                : requireNonNegative(request.deliveryChargePaisa(), "Delivery charge must not be negative");
        if (discount > subtotal) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DISCOUNT", "Discount cannot exceed the item subtotal");
        }

        UUID orderId = UUID.randomUUID();
        jdbc.update("""
                insert into orders(id, shop_id, customer_id, status, subtotal_paisa, discount_paisa,
                                   delivery_charge_paisa, delivery_cost_paisa, payment_method)
                values (?, ?, ?, 'PENDING', ?, ?, ?, ?, ?)
                """, orderId, shopId, customerId, subtotal, discount, deliveryCharge,
                request.deliveryCostPaisa() == null ? 0 : requireNonNegative(request.deliveryCostPaisa(), "Delivery cost must not be negative"),
                request.paymentMethod() == null || request.paymentMethod().isBlank()
                        ? "CASH_ON_DELIVERY" : request.paymentMethod().trim());
        for (ResolvedItem item : resolvedItems) {
            jdbc.update("""
                    insert into order_items(order_id, product_id, product_name, quantity,
                                            unit_price_paisa, cost_price_paisa)
                    values (?, ?, ?, ?, ?, ?)
                    """, orderId, item.productId(), item.productName(), item.quantity(),
                    item.unitPricePaisa(), item.costPricePaisa());
        }
        UUID userId = jdbc.queryForObject("select id from users where firebase_uid = ?", UUID.class, jwt.getSubject());
        jdbc.update("insert into order_status_history(order_id, old_status, new_status, changed_by) " +
                "values (?, null, 'PENDING', ?)", orderId, userId);
        return orderDetails(shopId, orderId);
    }

    @GetMapping("/orders")
    public Map<String, Object> listOrders(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int pageSize) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (page < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION",
                    "Page must be non-negative and pageSize must be between 1 and 100");
        }
        String normalizedStatus = status == null || status.isBlank() ? null : status.toUpperCase(Locale.ROOT);
        if (normalizedStatus != null && !STATUSES.contains(normalizedStatus)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Unknown order status");
        }
        if (from != null && to != null && to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE", "End date must not precede start date");
        }
        String term = search == null || search.isBlank() ? null : "%" + search.trim() + "%";
        OffsetDateTime fromTime = from == null ? null : from.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime toTime = to == null ? null : to.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        String where = """
                from orders o join customers c on c.id = o.customer_id
                where o.shop_id = ? and (cast(? as varchar) is null or o.status = ?)
                  and (cast(? as varchar) is null or c.name ilike ? or c.phone ilike ?)
                  and (cast(? as timestamptz) is null or o.created_at >= ?)
                  and (cast(? as timestamptz) is null or o.created_at < ?)
                """;
        Long total = jdbc.queryForObject("select count(*) " + where, Long.class,
                shopId, normalizedStatus, normalizedStatus, term, term, term,
                fromTime, fromTime, toTime, toTime);
        List<Map<String, Object>> items = jdbc.queryForList("""
                select o.id, o.status, o.subtotal_paisa, o.discount_paisa, o.delivery_charge_paisa,
                       o.payment_method, o.created_at, c.name as customer_name, c.phone as customer_phone
                """ + where + " order by o.created_at desc limit ? offset ?",
                shopId, normalizedStatus, normalizedStatus, term, term, term, fromTime, fromTime,
                toTime, toTime, pageSize, (long) page * pageSize);
        return Map.of("items", items, "page", page, "pageSize", pageSize, "total", total == null ? 0 : total);
    }

    @GetMapping("/orders/{id}")
    public Map<String, Object> getOrder(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId, @PathVariable UUID id) {
        tenants.requireShop(jwt.getSubject(), shopId);
        return orderDetails(shopId, id);
    }

    @PutMapping("/orders/{id}")
    @Transactional
    public Map<String, Object> updateOrder(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @PathVariable UUID id, @Valid @RequestBody CreateOrderRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String currentStatus = jdbc.query("""
                select status from orders where id = ? and shop_id = ? for update
                """, rs -> rs.next() ? rs.getString(1) : null, id, shopId);
        if (currentStatus == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        if (!"PENDING".equals(currentStatus)) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_EDITABLE",
                    "Only pending orders can be edited");
        }
        String phone = PhoneNumber.normalize(request.customer().phone());
        jdbc.update("""
                insert into customers(shop_id, name, phone, address) values (?, ?, ?, ?)
                on conflict(shop_id, phone) do update
                  set name = excluded.name, address = excluded.address, updated_at = now()
                """, shopId, request.customer().name().trim(), phone, blankToNull(request.customer().address()));
        UUID customerId = jdbc.queryForObject(
                "select id from customers where shop_id = ? and phone = ?", UUID.class, shopId, phone);
        long subtotal = 0;
        List<ResolvedItem> resolvedItems = new ArrayList<>();
        for (OrderItemRequest item : request.items()) {
            ResolvedItem resolved;
            if (item.productId() == null) {
                resolved = new ResolvedItem(null, requireText(item.name(), "Unmatched items need a name"),
                        item.quantity(), requireNonNegative(item.unitPricePaisa(), "Unmatched items need a price"),
                        item.costPricePaisa() == null ? 0 : requireNonNegative(item.costPricePaisa(), "Cost must not be negative"));
            } else {
                resolved = jdbc.query("""
                                select id, name, selling_price_paisa, cost_price_paisa
                                from products where id = ? and shop_id = ? and deleted_at is null
                                """,
                        rs -> rs.next() ? new ResolvedItem(rs.getObject("id", UUID.class), rs.getString("name"),
                                item.quantity(), rs.getLong("selling_price_paisa"), rs.getLong("cost_price_paisa")) : null,
                        item.productId(), shopId);
                if (resolved == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PRODUCT", "An order product is unavailable");
                }
            }
            resolvedItems.add(resolved);
            subtotal = Math.addExact(subtotal, Math.multiplyExact(resolved.unitPricePaisa(), resolved.quantity()));
        }
        long discount = request.discountPaisa() == null ? 0 : requireNonNegative(request.discountPaisa(), "Discount must not be negative");
        long delivery = request.deliveryChargePaisa() == null ? 0
                : requireNonNegative(request.deliveryChargePaisa(), "Delivery charge must not be negative");
        long deliveryCost = request.deliveryCostPaisa() == null ? 0
                : requireNonNegative(request.deliveryCostPaisa(), "Delivery cost must not be negative");
        if (discount > subtotal) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DISCOUNT", "Discount cannot exceed the item subtotal");
        }
        jdbc.update("""
                update orders set customer_id = ?, subtotal_paisa = ?, discount_paisa = ?,
                    delivery_charge_paisa = ?, delivery_cost_paisa = ?, payment_method = ?, updated_at = now()
                where id = ? and shop_id = ?
                """, customerId, subtotal, discount, delivery, deliveryCost,
                request.paymentMethod() == null || request.paymentMethod().isBlank()
                        ? "CASH_ON_DELIVERY" : request.paymentMethod().trim(), id, shopId);
        jdbc.update("delete from order_items where order_id = ?", id);
        for (ResolvedItem item : resolvedItems) {
            jdbc.update("""
                    insert into order_items(order_id, product_id, product_name, quantity,
                                            unit_price_paisa, cost_price_paisa)
                    values (?, ?, ?, ?, ?, ?)
                    """, id, item.productId(), item.productName(), item.quantity(),
                    item.unitPricePaisa(), item.costPricePaisa());
        }
        return orderDetails(shopId, id);
    }

    @PatchMapping("/orders/{id}/status")
    @Transactional
    public Map<String, Object> transition(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String next = request.status().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(next)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_STATUS", "Unknown order status");
        }
        String current = jdbc.query("""
                        select status from orders where id = ? and shop_id = ? for update
                        """, rs -> rs.next() ? rs.getString(1) : null, id, shopId);
        if (current == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        if (!allowedTransition(current, next)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_STATUS_TRANSITION",
                    "Cannot move an order from " + current + " to " + next);
        }
        if ("CONFIRMED".equals(next)) {
            adjustStock(id, shopId, false);
        } else if ("RETURNED".equals(next)
                || ("CANCELLED".equals(next) && "CONFIRMED".equals(current))) {
            adjustStock(id, shopId, true);
        }
        UUID userId = jdbc.queryForObject("select id from users where firebase_uid = ?", UUID.class, jwt.getSubject());
        jdbc.update("update orders set status = ?, updated_at = now() where id = ? and shop_id = ?",
                next, id, shopId);
        jdbc.update("insert into order_status_history(order_id, old_status, new_status, changed_by) values (?, ?, ?, ?)",
                id, current, next, userId);
        if ("RETURNED".equals(next) && request.returnShippingPaisa() != null) {
            long shipping = requireNonNegative(request.returnShippingPaisa(), "Return shipping must not be negative");
            jdbc.update("update orders set return_shipping_paisa = ? where id = ? and shop_id = ?", shipping, id, shopId);
        }
        return orderDetails(shopId, id);
    }

    @GetMapping("/orders/{id}/courier-slip")
    public Map<String, Object> courierSlip(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId, @PathVariable UUID id) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Map<String, Object> order = orderDetails(shopId, id);
        order.put("paperSize", "A6");
        order.put("printable", true);
        return order;
    }

    @PostMapping("/orders/parse-chat")
    @Transactional
    public Map<String, Object> parseChat(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @Valid @RequestBody ParseChatRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (request.text().length() > MAX_CHAT_LENGTH) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "CHAT_TOO_LONG",
                    "Chat text must be 8,000 characters or fewer");
        }
        if (llmEndpoint.isBlank() || llmApiKey.isBlank() || llmModel.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_PARSING_UNAVAILABLE",
                    "Chat parsing is not configured. Enter the order manually.");
        }
        lockShop("ai-usage:" + shopId);
        Long lastHour = jdbc.queryForObject(
                "select count(*) from ai_usage where shop_id = ? and requested_at > now() - interval '1 hour'",
                Long.class, shopId);
        if (lastHour != null && lastHour >= HOURLY_AI_LIMIT) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMIT",
                    "Chat parsing is temporarily rate limited. Enter the order manually.");
        }
        Long thisMonth = jdbc.queryForObject(
                "select count(*) from ai_usage where shop_id = ? and requested_at >= " +
                        "(date_trunc('month', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka')",
                Long.class, shopId);
        if (thisMonth != null && thisMonth >= MONTHLY_AI_LIMIT) {
            throw new ApiException(HttpStatus.FORBIDDEN, "AI_MONTHLY_LIMIT",
                    "This shop has reached its monthly chat parsing limit. Enter the order manually.");
        }
        jdbc.update("insert into ai_usage(shop_id) values (?)", shopId);
        List<Map<String, Object>> products = jdbc.queryForList(
                "select id, name, selling_price_paisa from products where shop_id = ? and deleted_at is null",
                shopId);
        try {
            JsonNode parsed = requestLlm(request.text(), products);
            return validateAndMatchParsed(parsed, products);
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientException exception) {
            logger.warn("Chat parsing failed for shop {}", shopId, exception);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_PARSE_FAILED",
                    "Could not parse this message. Enter the order manually.");
        }
    }

    @GetMapping("/reports/summary")
    public Map<String, Object> report(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        OffsetDateTime todayStart = today.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime tomorrow = today.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime monthStart = today.withDayOfMonth(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        Map<String, Object> todayStats = reportPeriod(shopId, todayStart, tomorrow);
        Map<String, Object> monthStats = reportPeriod(shopId, monthStart, tomorrow);
        Map<String, Object> statuses = new HashMap<>();
        jdbc.queryForList("select status, count(*) as count from orders where shop_id = ? " +
                        "and created_at >= ? and created_at < ? group by status",
                shopId, monthStart, tomorrow).forEach(row -> statuses.put((String) row.get("status"), row.get("count")));
        return Map.of("today", todayStats, "month", monthStats, "statusCounts", statuses);
    }

    @GetMapping("/billing/plan")
    public Map<String, Object> plan(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId) {
        tenants.requireShop(jwt.getSubject(), shopId);
        Long used = jdbc.queryForObject(
                "select count(*) from orders where shop_id = ? and created_at >= " +
                        "(date_trunc('month', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka')",
                Long.class, shopId);
        long count = used == null ? 0 : used;
        return Map.of("plan", "FREE", "monthlyOrderLimit", 30, "ordersUsed", count,
                "ordersRemaining", Math.max(0, 30 - count), "warningThreshold", 24,
                "limitReached", count >= 30);
    }

    private void enforceOrderLimit(UUID shopId) {
        Long count = jdbc.queryForObject(
                "select count(*) from orders where shop_id = ? and created_at >= " +
                        "(date_trunc('month', now() at time zone 'Asia/Dhaka') at time zone 'Asia/Dhaka')",
                Long.class, shopId);
        if (count != null && count >= 30) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FREE_PLAN_ORDER_LIMIT",
                    "The free plan includes 30 orders per calendar month");
        }
    }

    private void adjustStock(UUID orderId, UUID shopId, boolean restore) {
        List<Map<String, Object>> lockedProducts = jdbc.queryForList("""
                select p.id as product_id, p.name, p.stock from products p
                where p.shop_id = ? and p.id in
                    (select distinct product_id from order_items where order_id = ? and product_id is not null)
                order by p.id for update
                """, shopId, orderId);
        Map<UUID, Integer> stockByProduct = new HashMap<>();
                Map<UUID, String> productNameById = new HashMap<>();
                for (Map<String, Object> product : lockedProducts) {
                    UUID productId = (UUID) product.get("product_id");
                    stockByProduct.put(productId, ((Number) product.get("stock")).intValue());
                    productNameById.put(productId, (String) product.get("name"));
                }
        List<Map<String, Object>> items = jdbc.queryForList("""
                select product_id, sum(quantity)::integer as quantity from order_items
                where order_id = ? and product_id is not null group by product_id order by product_id
                """, orderId);
        List<String> shortages = new ArrayList<>();
        for (Map<String, Object> item : items) {
            UUID productId = (UUID) item.get("product_id");
            int quantity = ((Number) item.get("quantity")).intValue();
            Integer availableStock = stockByProduct.get(productId);
            if (availableStock == null) {
                throw new ApiException(HttpStatus.CONFLICT, "PRODUCT_UNAVAILABLE",
                        "An order product is no longer available in this shop");
            }
            int stock = availableStock;
            if (!restore && stock < quantity) {
                shortages.add(productNameById.get(productId) + " (" + productId + "): "
                        + quantity + " required, " + stock + " available");
                continue;
            }
            jdbc.update("update products set stock = ?, updated_at = now() where id = ? and shop_id = ?",
                    restore ? stock + quantity : stock - quantity, productId, shopId);
        }
        if (!shortages.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK",
                    "Insufficient stock for: " + String.join("; ", shortages));
        }
    }

    private Map<String, Object> orderDetails(UUID shopId, UUID orderId) {
        List<Map<String, Object>> orders = jdbc.queryForList("""
                select o.id, o.status, o.subtotal_paisa, o.discount_paisa, o.delivery_charge_paisa,
                       o.delivery_cost_paisa,
                       o.return_shipping_paisa, o.payment_method, o.courier_name, o.tracking_number,
                       o.created_at, c.id as customer_id, c.name as customer_name,
                       c.phone as customer_phone, c.address as customer_address
                from orders o join customers c on c.id = o.customer_id
                where o.id = ? and o.shop_id = ?
                """, orderId, shopId);
        if (orders.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found");
        }
        Map<String, Object> order = new HashMap<>(orders.getFirst());
        order.put("items", jdbc.queryForList("""
                select product_id, product_name, quantity, unit_price_paisa, cost_price_paisa
                from order_items where order_id = ? order by id
                """, orderId));
        order.put("history", jdbc.queryForList("""
                select old_status, new_status, changed_at from order_status_history
                where order_id = ? order by changed_at
                """, orderId));
        return order;
    }

    private Map<String, Object> reportPeriod(UUID shopId, OffsetDateTime from, OffsetDateTime to) {
        return jdbc.queryForMap("""
                select count(o.id) as orders,
                       coalesce(sum(o.subtotal_paisa - o.discount_paisa) filter (where o.status <> 'CANCELLED'), 0) as revenue_paisa,
                       coalesce(sum(case
                         when o.status = 'RETURNED' then -o.delivery_cost_paisa - o.return_shipping_paisa
                         when o.status = 'CANCELLED' then 0
                         else coalesce((select sum(oi.quantity * (oi.unit_price_paisa - oi.cost_price_paisa))
                                        from order_items oi where oi.order_id = o.id), 0)
                              - o.discount_paisa - o.delivery_cost_paisa
                       end), 0) as profit_paisa
                from orders o where o.shop_id = ? and o.created_at >= ? and o.created_at < ?
                """, shopId, from, to);
    }

    private void lockShop(String key) {
        jdbc.query("select pg_advisory_xact_lock(hashtext(?))", rs -> {
            rs.next();
            return null;
        }, key);
    }

    private JsonNode requestLlm(String chatText, List<Map<String, Object>> products) {
        String productList = products.stream()
                .map(p -> p.get("name") + " (" + p.get("selling_price_paisa") + " paisa)")
                .reduce((a, b) -> a + "\n" + b).orElse("(no products yet)");
        Map<String, Object> body = Map.of(
                "model", llmModel,
                "temperature", 0,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(
                        Map.of("role", "system", "content", """
                                Extract an order from the seller's pasted customer chat.
                                Return only JSON with keys customer{name,phone,address}, items[{name,quantity,unitPricePaisa}],
                                deliveryChargePaisa, discountPaisa, paymentMethod. Use null for unknown customer fields,
                                [] for no items, and 0 for unknown money fields. Do not invent a phone number.
                                """),
                        Map.of("role", "user", "content", "Catalog:\n" + productList + "\n\nMessage:\n" + chatText)));
        JsonNode response = restClient.post().uri(llmEndpoint)
                .header("Authorization", "Bearer " + llmApiKey)
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        JsonNode content = response == null ? null : response.at("/choices/0/message/content");
        if (content == null || !content.isTextual()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_PARSE_FAILED",
                    "The parser returned an invalid response. Enter the order manually.");
        }
        try {
            return objectMapper.readTree(content.asText());
        } catch (JsonProcessingException exception) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_PARSE_FAILED",
                    "The parser returned invalid order data. Enter the order manually.");
        }
    }

    private Map<String, Object> validateAndMatchParsed(JsonNode data, List<Map<String, Object>> products) {
        JsonNode items = data.path("items");
        if (!items.isArray()) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_PARSE_FAILED",
                    "The parser returned invalid order items. Enter the order manually.");
        }
        List<Map<String, Object>> matchedItems = new ArrayList<>();
        for (JsonNode item : items) {
            String name = item.path("name").asText("").trim();
            int quantity = item.path("quantity").asInt(0);
            long price = item.path("unitPricePaisa").asLong(0);
            if (name.isBlank() || quantity <= 0 || quantity > MAX_ITEM_QUANTITY
                    || price < 0 || price > MAX_ITEM_PRICE_PAISA) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_PARSE_FAILED",
                        "The parser returned invalid order items. Enter the order manually.");
            }
            Map<String, Object> match = products.stream()
                    .filter(product -> ((String) product.get("name")).equalsIgnoreCase(name))
                    .findFirst().orElse(null);
            Map<String, Object> result = new HashMap<>();
            result.put("name", name);
            result.put("quantity", quantity);
            result.put("unitPricePaisa", price);
            result.put("productId", match == null ? null : match.get("id"));
            result.put("matched", match != null);
            matchedItems.add(result);
        }
        JsonNode customer = data.path("customer");
        Map<String, Object> parsedCustomer = new HashMap<>();
        parsedCustomer.put("name", nullableText(customer.path("name")));
        parsedCustomer.put("phone", nullableText(customer.path("phone")));
        parsedCustomer.put("address", nullableText(customer.path("address")));
        return Map.of("customer", parsedCustomer, "items", matchedItems,
                "deliveryChargePaisa", Math.max(0, data.path("deliveryChargePaisa").asLong(0)),
                "discountPaisa", Math.max(0, data.path("discountPaisa").asLong(0)),
                "paymentMethod", nullableText(data.path("paymentMethod")) == null
                        ? "CASH_ON_DELIVERY" : nullableText(data.path("paymentMethod")),
                "requiresReview", true);
    }

    private boolean allowedTransition(String current, String next) {
        return OrderBusinessRules.allowedTransition(current, next);
    }

    private static String nullableText(JsonNode node) {
        return node == null || node.isNull() || node.asText().isBlank() ? null : node.asText().trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_ITEM", message);
        }
        return value.trim();
    }

    private static long requireNonNegative(Long value, String message) {
        if (value == null || value < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT", message);
        }
        return value;
    }

    public record CreateOrderRequest(
            @NotNull @Valid CustomerInput customer,
            @NotEmpty @Size(max = 100) @Valid List<OrderItemRequest> items,
            @Min(0) @Max(1_000_000_000_000L) Long discountPaisa,
            @Min(0) @Max(1_000_000_000_000L) Long deliveryChargePaisa,
            @Min(0) @Max(1_000_000_000_000L) Long deliveryCostPaisa,
            @Size(max = 40) String paymentMethod) {}

    public record CustomerInput(@NotBlank @Size(max = 200) String name,
                                @NotBlank @Size(max = 30) String phone,
                                @Size(max = 4000) String address) {}

    public record OrderItemRequest(
            UUID productId, @Size(max = 200) String name,
            @NotNull @Min(1) @Max(MAX_ITEM_QUANTITY) Integer quantity,
            @Min(0) @Max(MAX_ITEM_PRICE_PAISA) Long unitPricePaisa,
            @Min(0) @Max(MAX_ITEM_PRICE_PAISA) Long costPricePaisa) {}

    public record StatusRequest(@NotBlank String status, @Min(0) Long returnShippingPaisa) {}

    public record ParseChatRequest(@NotBlank String text) {}

    private record ResolvedItem(UUID productId, String productName, int quantity,
                                long unitPricePaisa, long costPricePaisa) {}
}
