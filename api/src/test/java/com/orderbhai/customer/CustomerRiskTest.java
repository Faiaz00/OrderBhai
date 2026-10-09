package com.orderbhai.customer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CustomerRiskTest {
    @Test
    void usesNewLabelBelowTwoCompletedOrders() {
        assertEquals("NEW", CustomerRisk.calculate(1, 1).label());
    }

    @Test
    void classifiesReturnRateBoundaries() {
        assertEquals("LOW", CustomerRisk.calculate(5, 0).label());
        assertEquals("LOW", CustomerRisk.calculate(10, 1).label());
        assertEquals("MEDIUM", CustomerRisk.calculate(5, 2).label());
        assertEquals("MEDIUM", CustomerRisk.calculate(10, 4).label());
        assertEquals("HIGH", CustomerRisk.calculate(10, 5).label());
    }
}
