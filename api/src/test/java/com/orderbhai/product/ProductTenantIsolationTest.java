package com.orderbhai.product;

import com.orderbhai.common.ApiExceptionHandler;
import com.orderbhai.common.SecurityConfig;
import com.orderbhai.common.TenantService;
import com.orderbhai.platform.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ProductCustomerController.class)
@Import({SecurityConfig.class, TenantService.class, ApiExceptionHandler.class, ProductTenantIsolationTest.TestBeans.class})
class ProductTenantIsolationTest {
    private static final String FIREBASE_UID = "tenant-isolation-user";
    private static final UUID MEMBER_SHOP_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_SHOP_ID = UUID.fromString("20000000-0000-0000-0000-000000000002");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestJdbcTemplate jdbc;

    @Test
    void productListIsLimitedToTheAuthenticatedUsersShop() throws Exception {
        mockMvc.perform(get("/api/v1/products")
                        .header("X-Shop-Id", MEMBER_SHOP_ID)
                        .with(jwt().jwt(token -> token.subject(FIREBASE_UID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Member product"));

        mockMvc.perform(get("/api/v1/products")
                        .header("X-Shop-Id", OTHER_SHOP_ID)
                        .with(jwt().jwt(token -> token.subject(FIREBASE_UID))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SHOP_ACCESS_DENIED"));

        assertEquals(List.of(MEMBER_SHOP_ID), jdbc.requestedProductShops);
    }

    @TestConfiguration
    static class TestBeans {
        @SuppressWarnings("unused")
        @Bean
        TestJdbcTemplate testJdbcTemplate() {
            return new TestJdbcTemplate();
        }

        @SuppressWarnings("unused")
        @Bean
        NotificationService testNotificationService(TestJdbcTemplate jdbc) {
            return new NotificationService(jdbc, RestClient.builder(), "", "", "", "");
        }
    }

    static class TestJdbcTemplate extends JdbcTemplate {
        private final List<UUID> requestedProductShops = new ArrayList<>();

        @Override
        public void afterPropertiesSet() {}

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (!sql.contains("select exists") || !FIREBASE_UID.equals(args[0])) {
                throw new AssertionError("Unexpected membership query");
            }
            return requiredType.cast(MEMBER_SHOP_ID.equals(args[1]));
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql, Object... args) {
            UUID shopId = (UUID) args[0];
            requestedProductShops.add(shopId);
            if (shopId.equals(MEMBER_SHOP_ID)) {
                return List.of(Map.of("name", "Member product"));
            }
            throw new AssertionError("Product data requested for a shop the user cannot access");
        }
    }
}
