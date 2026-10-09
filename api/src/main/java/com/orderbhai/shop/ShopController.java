package com.orderbhai.shop;

import com.orderbhai.platform.NotificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/shops")
public class ShopController {
    private final JdbcTemplate jdbc;
    private final NotificationService notifications;

    public ShopController(JdbcTemplate jdbc, NotificationService notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    @GetMapping
    public List<Map<String, Object>> shops(@AuthenticationPrincipal Jwt jwt) {
        return jdbc.queryForList("""
                select s.id, s.name, sm.role
                from shops s join shop_members sm on sm.shop_id = s.id
                join users u on u.id = sm.user_id
                where u.firebase_uid = ? and s.deleted_at is null order by s.created_at
                """, jwt.getSubject());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateShop request) {
        String uid = jwt.getSubject();
        String email = jwt.getClaimAsString("email");
        jdbc.update("""
                insert into users(firebase_uid, email, display_name)
                values (?, ?, ?) on conflict(firebase_uid) do nothing
                """, uid, email, jwt.getClaimAsString("name"));
        UUID userId = jdbc.queryForObject("select id from users where firebase_uid = ?", UUID.class, uid);
        UUID shopId = UUID.randomUUID();
        jdbc.update("insert into shops(id, name) values (?, ?)", shopId, request.name().trim());
        jdbc.update("insert into shop_members(shop_id, user_id, role) values (?, ?, 'OWNER')", shopId, userId);
        jdbc.update("insert into shop_settings(shop_id) values (?)", shopId);
        jdbc.update("insert into subscriptions(shop_id, plan_code, status) values (?, 'FREE', 'ACTIVE')", shopId);
        notifications.sendWelcome(shopId, email, request.name().trim());
        return Map.of("id", shopId, "name", request.name().trim(), "role", "OWNER");
    }

    public record CreateShop(@NotBlank @Size(max = 160) String name) {}
}
