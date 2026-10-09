package com.orderbhai.order;

import java.util.Set;

public final class OrderBusinessRules {
    private OrderBusinessRules() {}

    public static boolean allowedTransition(String current, String next) {
        return switch (current) {
            case "PENDING" -> Set.of("CONFIRMED", "CANCELLED").contains(next);
            case "CONFIRMED" -> Set.of("SHIPPED", "CANCELLED").contains(next);
            case "SHIPPED" -> Set.of("DELIVERED", "RETURNED").contains(next);
            default -> false;
        };
    }

    public static long profit(long sellingTotalPaisa, long costTotalPaisa, long discountPaisa,
                              long deliveryCostPaisa, boolean returned, long returnShippingPaisa) {
        if (returned) {
            return Math.negateExact(Math.addExact(deliveryCostPaisa, returnShippingPaisa));
        }
        return Math.subtractExact(Math.subtractExact(
                Math.subtractExact(sellingTotalPaisa, discountPaisa), costTotalPaisa), deliveryCostPaisa);
    }
}
