package com.orderbhai.order;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderBusinessRulesTest {
    @Test
    void acceptsOnlyDocumentedStatusTransitions() {
        assertTrue(OrderBusinessRules.allowedTransition("PENDING", "CONFIRMED"));
        assertTrue(OrderBusinessRules.allowedTransition("PENDING", "CANCELLED"));
        assertTrue(OrderBusinessRules.allowedTransition("SHIPPED", "RETURNED"));
        assertFalse(OrderBusinessRules.allowedTransition("DELIVERED", "RETURNED"));
        assertFalse(OrderBusinessRules.allowedTransition("PENDING", "SHIPPED"));
    }

    @Test
    void calculatesOrderProfitInPaisaAndReturnedLoss() {
        assertEquals(2_500, OrderBusinessRules.profit(10_000, 6_000, 500, 1_000, false, 0));
        assertEquals(-1_500, OrderBusinessRules.profit(10_000, 6_000, 500, 1_000, true, 500));
    }
}
