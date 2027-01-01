package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.EntryType;
import com.kiosq.zledger.domain.enums.ReferenceType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Detail transaksi jurnal beserta seluruh entri debit/credit (audit trail).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransactionDetailResponse {

    private UUID id;
    private String idempotencyKey;
    private ReferenceType referenceType;
    private String description;
    private LocalDateTime createdAt;
    /** Pemilik dompet yang bertransaksi (untuk SETTLEMENT: tokonya), bukan akun sistem. */
    private String ownerId;
    private BigDecimal totalDebit;
    private BigDecimal totalCredit;
    private boolean balanced;
    /** Jurnal REFUND yang membalik transaksi ini; null bila belum, atau baru sebagian. */
    private UUID reversedById;
    /** Yang sudah dikembalikan sejauh ini. */
    private BigDecimal refundedAmount;
    private List<Entry> entries;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entry {
        private UUID id;
        private UUID accountId;
        private String ownerId;
        private AccountType accountType;
        private Currency currency;
        private EntryType entryType;
        private BigDecimal amount;
        private LocalDateTime createdAt;
    }
}
