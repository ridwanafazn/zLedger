package com.kiosq.zledger.service;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Pintu modul pesanan ke voucher potongan. Voucher dibeli dengan poin, lalu dipakai sekali di satu pesanan.
 */
public interface CouponPort {

    /**
     * Mengunci voucher milik pembeli untuk satu pesanan.
     *
     * @return besar potongannya
     */
    BigDecimal claim(UUID redemptionId, String ownerId, UUID orderId, BigDecimal subtotal);

    /** Pesanan batal atau kedaluwarsa: voucher bisa dipakai lagi. */
    void release(UUID orderId);
}
