package com.kiosq.zledger.service;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Pintu modul pesanan ke ledger. Kunci jurnalnya nomor pesanan atau pengembalian, jadi permintaan yang
 * dikirim ulang dijawab dengan jurnal yang sama (ADR-014).
 */
public interface OrderLedger {

    /** @param subsidy potongan voucher, ditanggung kantor pusat sehingga toko menerima harga penuh */
    record Payment(UUID orderId, String orderNumber, String customerId, String storeId,
                   BigDecimal idr, BigDecimal points, BigDecimal subsidy) {
    }

    /** Nilai satu pengembalian saja, bukan kumulatif. */
    record Refund(UUID refundId, String orderNumber, UUID paymentId, String customerId, String storeId,
                  BigDecimal idr, BigDecimal points, BigDecimal subsidy) {
    }

    record Refunded(UUID transactionId, BigDecimal pointsRevoked) {
    }

    /** @return id jurnal pembayaran */
    @PostExchange("/internal/ledger/payments")
    UUID payOrder(@RequestBody Payment payment);

    @PostExchange("/internal/ledger/refunds")
    Refunded refundOrder(@RequestBody Refund refund);
}
