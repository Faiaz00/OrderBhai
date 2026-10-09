package com.orderbhai.customer;

import com.orderbhai.common.ApiException;
import org.springframework.http.HttpStatus;

public final class PhoneNumber {
    private PhoneNumber() {}

    public static String normalize(String input) {
        if (input == null) {
            throw invalid();
        }
        String value = input.replaceAll("[\\s()-]", "");
        if (value.matches("01[3-9]\\d{8}")) {
            return "+88" + value;
        }
        if (value.matches("8801[3-9]\\d{8}")) {
            return "+" + value;
        }
        if (value.matches("\\+8801[3-9]\\d{8}")) {
            return value;
        }
        throw invalid();
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PHONE",
                "Phone must be a valid Bangladeshi mobile number");
    }
}
