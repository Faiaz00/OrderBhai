package com.orderbhai.common;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
@Profile("local")
@ConditionalOnProperty(prefix = "app.auth", name = "demo-account-enabled", havingValue = "true", matchIfMissing = true)
public class LocalDemoAccountRunner implements ApplicationRunner {
    private static final String DEMO_UID = "local:orderbhai-demo";
    private static final String DEMO_EMAIL = "demo@orderbhai.local";
    private static final String DEMO_PASSWORD = "Demo1234!";

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;

    public LocalDemoAccountRunner(JdbcTemplate jdbc, PasswordEncoder passwordEncoder) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        jdbc.update("""
                insert into users(firebase_uid, email, display_name, password_hash)
                values (?, ?, 'Demo Seller', ?)
                on conflict (firebase_uid) do nothing
                """, DEMO_UID, DEMO_EMAIL, passwordEncoder.encode(DEMO_PASSWORD));
        UUID userId = jdbc.queryForObject(
                "select id from users where firebase_uid = ?", UUID.class, DEMO_UID);

        UUID shopId = jdbc.query("""
                select s.id from shops s
                join shop_members sm on sm.shop_id = s.id
                where sm.user_id = ? and s.name = 'Demo Shop'
                limit 1
                """, result -> result.next() ? result.getObject(1, UUID.class) : null, userId);
        if (shopId == null) {
            shopId = UUID.randomUUID();
            jdbc.update("insert into shops(id, name) values (?, 'Demo Shop')", shopId);
            jdbc.update("insert into shop_members(shop_id, user_id, role) values (?, ?, 'OWNER')", shopId, userId);
        }
        jdbc.update("insert into shop_settings(shop_id) values (?) on conflict do nothing", shopId);
        jdbc.update("""
                insert into subscriptions(shop_id, plan_code, status)
                select ?, 'FREE', 'ACTIVE'
                where not exists (select 1 from subscriptions where shop_id = ? and status = 'ACTIVE')
                """, shopId, shopId);
        jdbc.update("insert into platform_admins(user_id) values (?) on conflict do nothing", userId);
    }
}
