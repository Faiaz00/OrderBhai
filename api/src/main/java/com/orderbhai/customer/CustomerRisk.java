package com.orderbhai.customer;

public record CustomerRisk(String label, long completedOrders, long returnedOrders, double returnRate) {
    public static CustomerRisk calculate(long completedOrders, long returnedOrders) {
        if (completedOrders < 0 || returnedOrders < 0 || returnedOrders > completedOrders) {
            throw new IllegalArgumentException("Risk counts must be non-negative and returns cannot exceed completed orders");
        }
        double rate = completedOrders == 0 ? 0.0 : (double) returnedOrders / completedOrders;
        String label = completedOrders < 2 ? "NEW"
                : rate < 0.20 ? "LOW" : rate <= 0.40 ? "MEDIUM" : "HIGH";
        return new CustomerRisk(label, completedOrders, returnedOrders, rate);
    }
}
