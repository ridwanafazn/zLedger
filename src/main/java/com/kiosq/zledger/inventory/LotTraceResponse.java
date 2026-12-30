package com.kiosq.zledger.inventory;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Perjalanan satu batch: dari penerimaan sampai pembeli.
 *
 * @param received jumlah yang diterima dari supplier
 * @param sold     dibawa pembeli, sudah dikurangi yang dikembalikan
 * @param sales    paling banyak 100 pesanan
 * @param recall   {@code null} bila batch ini tidak ditarik
 */
public record LotTraceResponse(UUID lotId, String lotCode, LocalDate expiresOn, String sku, String name, long received,
                               long sold, List<Place> places, List<Moving> moving, List<Sale> sales, RecallResponse recall) {

    public record Place(UUID locationId, String name, int onHand, int quarantined, boolean removed) {
    }

    public record Moving(UUID transferId, String transferNumber, String from, String to, int quantity) {
    }

    public record Sale(UUID orderId, String orderNumber, String store, int quantity) {
    }
}
