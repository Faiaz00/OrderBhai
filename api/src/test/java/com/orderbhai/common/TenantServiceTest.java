package com.orderbhai.common;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TenantServiceTest {
    @Test
    void deniesAUserWhoIsNotAMemberOfTheRequestedShop() {
        JdbcTemplate jdbc = new JdbcTemplate() {
            @Override
            public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                return requiredType.cast(Boolean.FALSE);
            }
        };
        UUID shopId = UUID.randomUUID();

        ApiException error = assertThrows(ApiException.class,
                () -> new TenantService(jdbc).requireShop("firebase-user", shopId));

        assertEquals(HttpStatus.FORBIDDEN, error.status());
        assertEquals("SHOP_ACCESS_DENIED", error.code());
    }
}
