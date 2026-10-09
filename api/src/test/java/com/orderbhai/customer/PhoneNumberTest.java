package com.orderbhai.customer;

import com.orderbhai.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PhoneNumberTest {
    @Test
    void normalizesSupportedBangladeshMobileFormats() {
        assertEquals("+8801712345678", PhoneNumber.normalize("01712345678"));
        assertEquals("+8801712345678", PhoneNumber.normalize("8801712345678"));
        assertEquals("+8801712345678", PhoneNumber.normalize("+880 1712-345678"));
    }

    @Test
    void rejectsInvalidAndNonBangladeshNumbers() {
        assertThrows(ApiException.class, () -> PhoneNumber.normalize("0171234567"));
        assertThrows(ApiException.class, () -> PhoneNumber.normalize("+14155552671"));
        assertThrows(ApiException.class, () -> PhoneNumber.normalize(null));
    }
}
