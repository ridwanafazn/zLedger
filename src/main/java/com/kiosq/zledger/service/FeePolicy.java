package com.kiosq.zledger.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Potongan pencairan yang ditentukan perjanjian, bukan oleh admin yang membuat batch-nya.
 */
public interface FeePolicy {

    /**
     * @return kosong bila toko ini tidak punya perjanjian di periode itu
     * @throws IllegalArgumentException bila tarifnya berubah di tengah periode
     */
    Optional<BigDecimal> percentFor(String merchantId, LocalDateTime periodStart, LocalDateTime periodEnd);
}
