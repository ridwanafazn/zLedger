package com.kiosq.zledger.infrastructure;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * Rupiah untuk pesan kesalahan yang dibaca pembeli.
 */
public final class Rupiah {

    private Rupiah() {
    }

    public static String format(BigDecimal amount) {
        return format(amount.longValue());
    }

    public static String format(long amount) {
        return String.format(Locale.of("id", "ID"), "Rp%,d", amount);
    }
}
