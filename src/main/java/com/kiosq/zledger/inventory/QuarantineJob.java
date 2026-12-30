package com.kiosq.zledger.inventory;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Memisahkan batch yang baru kedaluwarsa. Penjualannya sudah tertolak sejak tanggalnya lewat; job ini yang mengurangi
 * stoknya, jadi pembeli tidak lagi melihatnya tersedia.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class QuarantineJob {

    private final LotService lots;

    @Scheduled(initialDelayString = "${app.stock.quarantine-interval-ms:300000}",
            fixedDelayString = "${app.stock.quarantine-interval-ms:300000}")
    int sweep() {
        int moved = lots.sweepBlocked();
        if (moved > 0) {
            log.info("{} barang ditarik atau kedaluwarsa dipisahkan dari stok", moved);
        }
        return moved;
    }
}
