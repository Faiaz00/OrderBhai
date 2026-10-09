package com.orderbhai.product;

import com.orderbhai.common.ApiException;
import com.orderbhai.common.TenantService;
import com.orderbhai.customer.CustomerRisk;
import com.orderbhai.customer.PhoneNumber;
import com.orderbhai.platform.NotificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ProductCustomerController {
    private static final long MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    private final JdbcTemplate jdbc;
    private final TenantService tenants;
    private final NotificationService notifications;
    private final String cloudName;
    private final String cloudApiKey;
    private final String cloudSecret;
    private final String cloudUploadPreset;

    public ProductCustomerController(
            JdbcTemplate jdbc, TenantService tenants, NotificationService notifications,
            @Value("${app.cloudinary.cloud-name:}") String cloudName,
            @Value("${app.cloudinary.api-key:}") String cloudApiKey,
            @Value("${app.cloudinary.api-secret:}") String cloudSecret,
            @Value("${app.cloudinary.upload-preset:}") String cloudUploadPreset) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.notifications = notifications;
        this.cloudName = cloudName;
        this.cloudApiKey = cloudApiKey;
        this.cloudSecret = cloudSecret;
        this.cloudUploadPreset = cloudUploadPreset;
    }

    @GetMapping("/products")
    public List<Map<String, Object>> products(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @RequestParam(defaultValue = "false") boolean includeDeleted) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String query = "select id, name, sku, selling_price_paisa, cost_price_paisa, stock, " +
                "low_stock_threshold, photo_url, created_at, updated_at from products where shop_id = ? " +
                (includeDeleted ? "" : "and deleted_at is null ") + "order by created_at desc";
        return jdbc.queryForList(query, shopId);
    }

    @PostMapping("/products")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createProduct(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @Valid @RequestBody ProductRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into products(id, shop_id, name, sku, selling_price_paisa, cost_price_paisa,
                                     stock, low_stock_threshold, photo_url)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, shopId, request.name().trim(), blankToNull(request.sku()),
                request.sellingPricePaisa(), request.costPricePaisa(), request.stock(),
                request.lowStockThreshold(), blankToNull(request.photoUrl()));
        notifyLowStock(shopId, request, id);
        return jdbc.queryForMap("select id, name, sku, selling_price_paisa, cost_price_paisa, stock, " +
                "low_stock_threshold, photo_url from products where id = ? and shop_id = ?", id, shopId);
    }

    @PutMapping("/products/{id}")
    public Map<String, Object> updateProduct(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @PathVariable UUID id, @Valid @RequestBody ProductRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        int updated = jdbc.update("""
                update products set name = ?, sku = ?, selling_price_paisa = ?, cost_price_paisa = ?,
                    stock = ?, low_stock_threshold = ?, photo_url = ?, updated_at = now()
                where id = ? and shop_id = ? and deleted_at is null
                """, request.name().trim(), blankToNull(request.sku()), request.sellingPricePaisa(),
                request.costPricePaisa(), request.stock(), request.lowStockThreshold(),
                blankToNull(request.photoUrl()), id, shopId);
        if (updated == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND", "Product not found");
        }
        notifyLowStock(shopId, request, id);
        return jdbc.queryForMap("select id, name, sku, selling_price_paisa, cost_price_paisa, stock, " +
                "low_stock_threshold, photo_url from products where id = ? and shop_id = ?", id, shopId);
    }

    @DeleteMapping("/products/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteProduct(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId, @PathVariable UUID id) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (jdbc.update("update products set deleted_at = now(), updated_at = now() " +
                "where id = ? and shop_id = ? and deleted_at is null", id, shopId) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "PRODUCT_NOT_FOUND", "Product not found");
        }
    }

    @PostMapping("/products/upload-signature")
    public Map<String, Object> uploadSignature(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @Valid @RequestBody UploadRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        if (!List.of("image/jpeg", "image/png", "image/webp").contains(request.contentType())
                || request.sizeBytes() > MAX_UPLOAD_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_UPLOAD",
                    "Only JPEG, PNG, or WebP images up to 5 MB are allowed");
        }
        if (cloudName.isBlank() || cloudApiKey.isBlank() || cloudSecret.isBlank() || cloudUploadPreset.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UPLOAD_NOT_CONFIGURED",
                    "Product photo uploads are not configured");
        }
        long timestamp = Instant.now().getEpochSecond();
        String folder = "orderbhai/" + shopId;
        String signature = sha1("folder=" + folder + "&timestamp=" + timestamp +
                "&upload_preset=" + cloudUploadPreset + cloudSecret);
        return Map.of("cloudName", cloudName, "apiKey", cloudApiKey, "timestamp", timestamp,
                "folder", folder, "uploadPreset", cloudUploadPreset, "signature", signature, "uploadUrl",
                "https://api.cloudinary.com/v1_1/" + cloudName + "/image/upload");
    }

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @RequestParam(required = false) String search) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String term = search == null ? "%" : "%" + search.trim() + "%";
        return jdbc.queryForList("""
                select id, name, phone, address, created_at from customers
                where shop_id = ? and (name ilike ? or phone ilike ?)
                order by created_at desc limit 200
                """, shopId, term, term);
    }

    @PostMapping("/customers")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createCustomer(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @Valid @RequestBody CustomerRequest request) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String phone = PhoneNumber.normalize(request.phone());
        jdbc.update("""
                insert into customers(shop_id, name, phone, address) values (?, ?, ?, ?)
                on conflict(shop_id, phone) do update
                  set name = excluded.name, address = excluded.address, updated_at = now()
                """, shopId, request.name().trim(), phone, blankToNull(request.address()));
        return jdbc.queryForMap("select id, name, phone, address from customers where shop_id = ? and phone = ?",
                shopId, phone);
    }

    @GetMapping("/customers/risk")
    public Map<String, Object> risk(
            @AuthenticationPrincipal Jwt jwt, @RequestHeader("X-Shop-Id") UUID shopId,
            @RequestParam String phone) {
        tenants.requireShop(jwt.getSubject(), shopId);
        String normalized = PhoneNumber.normalize(phone);
        Map<String, Object> counts = jdbc.queryForMap("""
                select count(o.id) filter (where o.status in ('DELIVERED', 'RETURNED')) as completed_orders,
                       count(o.id) filter (where o.status = 'RETURNED') as returned_orders
                from customers c left join orders o on o.customer_id = c.id and o.shop_id = c.shop_id
                where c.shop_id = ? and c.phone = ?
                """, shopId, normalized);
        CustomerRisk risk = CustomerRisk.calculate(
                ((Number) counts.get("completed_orders")).longValue(),
                ((Number) counts.get("returned_orders")).longValue());
        return Map.of("phone", normalized, "label", risk.label(),
                "completedOrders", risk.completedOrders(), "returnedOrders", risk.returnedOrders(),
                "returnRate", risk.returnRate());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private void notifyLowStock(UUID shopId, ProductRequest request, UUID productId) {
        if (request.stock() <= request.lowStockThreshold()) {
            notifications.sendLowStockAlert(shopId, productId, request.name().trim(), request.stock(), request.lowStockThreshold());
        }
    }

    private static String sha1(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-1 is unavailable", exception);
        }
    }

    public record ProductRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 80) String sku,
            @NotNull @Min(0) @Max(1_000_000_000L) Long sellingPricePaisa,
            @NotNull @Min(0) @Max(1_000_000_000L) Long costPricePaisa,
            @NotNull @Min(0) Integer stock,
            @NotNull @Min(0) Integer lowStockThreshold,
            @Size(max = 2048) String photoUrl) {}

    public record CustomerRequest(@NotBlank @Size(max = 200) String name,
                                  @NotBlank @Size(max = 30) String phone,
                                  @Size(max = 4000) String address) {}

    public record UploadRequest(@NotBlank @Size(max = 100) String contentType,
                                @NotNull @Min(1) @Max(MAX_UPLOAD_BYTES) Long sizeBytes) {}
}
