package com.kiosq.zledger.service;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Pintu modul pesanan ke ledger. Dipanggil di dalam transaksi pesanan, setelah pesanan dan stoknya terkunci.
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
    UUID payOrder(Payment payment);

    Refunded refundOrder(Refund refund);
}
