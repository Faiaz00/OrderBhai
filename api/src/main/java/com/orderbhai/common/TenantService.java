package com.orderbhai.common;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TenantService {
    private final JdbcTemplate jdbc;

    public TenantService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID requireShop(String uid, UUID shopId) {
        if (shopId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SHOP_REQUIRED", "Provide an X-Shop-Id header");
        }
        Boolean member = jdbc.queryForObject(
                "select exists(select 1 from shop_members sm join users u on u.id = sm.user_id " +
                        "join shops s on s.id = sm.shop_id " +
                        "where u.firebase_uid = ? and sm.shop_id = ? and s.deleted_at is null)",
                Boolean.class, uid, shopId);
        if (!Boolean.TRUE.equals(member)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SHOP_ACCESS_DENIED", "You do not have access to this shop");
        }
        return shopId;
    }
}
