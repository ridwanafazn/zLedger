package com.kiosq.zledger.order;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Melepas stok pesanan yang tidak dibayar sampai batas waktunya.
 * <p>
 * Satu transaksi per pesanan: satu transaksi untuk banyak pesanan akan mengunci stok di luar urutan (ADR-008).
 */
@Component
@RequiredArgsConstructor
@Slf4j
class OrderExpiryJob {

    private static final int PER_ROUND = 500;

    private final OrderRepository repository;
    private final OrderService orders;

    @Scheduled(fixedDelayString = "${app.order.expiry-interval-ms:15000}")
    int expireDue() {
        List<UUID> due = repository.due(PER_ROUND);
        int expired = 0;
        for (UUID id : due) {
            try {
                expired += orders.expire(id) ? 1 : 0;
            } catch (RuntimeException ex) {
                // Dicoba lagi di putaran berikutnya; pesanan lain tidak ikut tertahan.
                log.error("Pesanan {} gagal dikedaluwarsakan", id, ex);
            }
        }
        if (expired > 0) {
            log.info("{} pesanan kedaluwarsa, stoknya dilepas", expired);
        }
        return expired;
    }
}
