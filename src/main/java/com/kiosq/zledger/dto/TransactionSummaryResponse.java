package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.enums.ReferenceType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Ringkasan satu transaksi jurnal untuk endpoint daftar transaksi.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransactionSummaryResponse {

    private UUID id;
    private String idempotencyKey;
    private ReferenceType referenceType;
    private String description;
    private LocalDateTime createdAt;
    private int entryCount;
    private BigDecimal totalAmount;
    /** Pemilik dompet yang bertransaksi (untuk SETTLEMENT: tokonya), bukan akun sistem. */
    private String ownerId;
    /** Pemilik akun yang didebit; untuk PAYMENT ini pelanggannya. */
    private String payerId;
    /** Jurnal REFUND yang membalik transaksi ini; null bila belum, atau baru sebagian. */
    private UUID reversedById;
    /** Yang sudah dikembalikan sejauh ini, dalam satuan {@code totalAmount}. */
    private BigDecimal refundedAmount;
}
