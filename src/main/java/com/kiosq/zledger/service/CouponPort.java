package com.kiosq.zledger.service;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.PostExchange;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Pintu modul pesanan ke voucher potongan. Voucher dibeli dengan poin, lalu dipakai sekali di satu
 * pesanan. Keduanya aman diulang (ADR-014).
 */
public interface CouponPort {

    /**
     * Mengunci voucher milik pembeli untuk satu pesanan.
     *
     * @return besar potongannya
     */
    @PostExchange("/internal/coupons/{redemptionId}/claim")
    BigDecimal claim(@PathVariable UUID redemptionId, @RequestParam String ownerId, @RequestParam UUID orderId,
                     @RequestParam BigDecimal subtotal);

    /** Pesanan batal atau kedaluwarsa: voucher bisa dipakai lagi. */
    @PostExchange("/internal/coupons/orders/{orderId}/release")
    void release(@PathVariable UUID orderId);
}
