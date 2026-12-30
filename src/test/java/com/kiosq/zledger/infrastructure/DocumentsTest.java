package com.kiosq.zledger.infrastructure;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentsTest {

    @Test
    void numbersStayUniqueOnABusyDay() {
        Set<String> numbers = new HashSet<>();
        for (int i = 0; i < 200_000; i++) {
            numbers.add(Documents.number("KSQ"));
        }
        assertEquals(200_000, numbers.size());
        String number = numbers.iterator().next();
        assertTrue(number.matches("KSQ-\\d{6}-[2-9A-HJ-NP-Z]{8}"), number);
    }
}
