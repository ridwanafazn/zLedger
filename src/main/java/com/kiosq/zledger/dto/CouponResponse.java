package com.kiosq.zledger.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Voucher yang sudah ditukar pembeli. {@code id} dikirim sebagai {@code voucherRedemptionId} saat memesan.
 *
 * @param discountAmount 0 berarti hadiah barang, bukan potongan belanja
 * @param usedOrderId    pesanan yang memakainya, {@code null} bila belum dipakai
 */
public record CouponResponse(UUID id, String code, String name, String description, BigDecimal discountAmount,
                             BigDecimal minSpend, LocalDateTime endsAt, UUID usedOrderId, boolean usable) {
}
