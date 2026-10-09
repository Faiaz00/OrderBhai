package com.orderbhai.platform;

import com.orderbhai.customer.PhoneNumber;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Service
public class SharedRiskService {
    private final JdbcTemplate jdbc;
    private final String salt;

    public SharedRiskService(JdbcTemplate jdbc, @Value("${app.shared-risk.salt:}") String salt) {
        this.jdbc = jdbc;
        this.salt = salt;
    }

    public void recordOutcome(UUID shopId, UUID orderId, String status) {
        if ((!status.equals("DELIVERED") && !status.equals("RETURNED")) || salt.isBlank()) return;
        Map<String, Object> customer = jdbc.query("""
                select c.phone, c.shared_risk_opt_out,
                       coalesce(ss.shared_risk_enabled, true) enabled
                from orders o join customers c on c.id = o.customer_id
                left join shop_settings ss on ss.shop_id = o.shop_id
                where o.id = ? and o.shop_id = ?
                """, rs -> rs.next() ? Map.of(
                "phone", rs.getString("phone"),
                "optOut", rs.getBoolean("shared_risk_opt_out"),
                "enabled", rs.getBoolean("enabled")) : null, orderId, shopId);
        if (customer == null || Boolean.TRUE.equals(customer.get("optOut"))
                || !Boolean.TRUE.equals(customer.get("enabled"))) return;
        jdbc.update("""
                insert into shared_risk_outcomes(shop_id, order_id, phone_hash, outcome, outcome_date)
                values (?, ?, ?, ?, ?)
                on conflict(order_id, outcome) do nothing
                """, shopId, orderId, hash((String) customer.get("phone")), status,
                LocalDate.now(java.time.ZoneId.of("Asia/Dhaka")));
    }

    public boolean isConfigured() {
        return !salt.isBlank();
    }

    public Map<String, Object> profile(UUID shopId, UUID customerId) {
        Map<String, Object> customer = jdbc.query("""
                select c.phone, c.shared_risk_opt_out, coalesce(ss.shared_risk_enabled, true) enabled
                from customers c left join shop_settings ss on ss.shop_id = c.shop_id
                where c.id = ? and c.shop_id = ?
                """, rs -> rs.next() ? Map.of(
                "phone", rs.getString("phone"),
                "optOut", rs.getBoolean("shared_risk_opt_out"),
                "enabled", rs.getBoolean("enabled")) : null, customerId, shopId);
        if (customer == null) return null;
        if (salt.isBlank() || Boolean.TRUE.equals(customer.get("optOut"))
                || !Boolean.TRUE.equals(customer.get("enabled"))) {
            return Map.of("available", false, "delivered", 0, "returned", 0,
                    "optedOut", customer.get("optOut"),
                    "message", "Shared risk information is unavailable or disabled.");
        }
        Map<String, Object> outcomes = jdbc.queryForMap("""
                select count(*) filter (where outcome = 'DELIVERED') delivered,
                       count(*) filter (where outcome = 'RETURNED') returned
                from shared_risk_outcomes
                where phone_hash = ? and outcome_date >= ? and shop_id <> ?
                """, hash((String) customer.get("phone")),
                LocalDate.now(java.time.ZoneId.of("Asia/Dhaka")).minusDays(365), shopId);
        return Map.of("available", true, "delivered", outcomes.get("delivered"),
                "returned", outcomes.get("returned"), "windowDays", 365,
                "optedOut", false);
    }

    public boolean setOptOut(UUID shopId, UUID customerId, boolean optOut) {
        String phone = jdbc.query("""
                select phone from customers where id = ? and shop_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, customerId, shopId);
        if (phone == null) return false;
        jdbc.update("update customers set shared_risk_opt_out = ?, updated_at = now() where id = ? and shop_id = ?",
                optOut, customerId, shopId);
        if (optOut && !salt.isBlank()) {
            jdbc.update("delete from shared_risk_outcomes where phone_hash = ?", hash(phone));
        }
        return true;
    }

    private String hash(String phone) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((salt + ":" + PhoneNumber.normalize(phone)).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to hash shared-risk phone number", exception);
        }
    }
}
