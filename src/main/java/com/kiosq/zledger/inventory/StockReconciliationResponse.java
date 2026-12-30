package com.kiosq.zledger.inventory;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Hasil membandingkan stok dengan jumlah pergerakannya.
 *
 * @param unknownReferences SKU atau lokasi di stok yang tidak ada di katalog atau daftar lokasi
 * @param reservedDiscrepancies stok yang ditahan tidak sama dengan reservasi pesanan yang berjalan
 * @param lotDiscrepancies jumlah batch melebihi stok, atau tidak sama dengan pergerakannya
 * @param discrepancies     paling banyak 20 selisih pertama
 */
public record StockReconciliationResponse(String status, long balancesChecked, long movementsChecked,
                                          int discrepancyCount, List<Discrepancy> discrepancies,
                                          List<ReservedDiscrepancy> reservedDiscrepancies,
                                          List<LotDiscrepancy> lotDiscrepancies,
                                          List<String> unknownReferences, long durationMs, Instant completedAt) {

    public record Discrepancy(UUID locationId, String sku, long onHand, long movementTotal) {
    }

    /** @param onHand stok di lokasi itu, atau jumlah pergerakan batch-nya */
    public record LotDiscrepancy(UUID locationId, String sku, long lotTotal, long onHand) {
    }

    public record ReservedDiscrepancy(UUID locationId, String sku, long reserved, long reservedByOrders) {
    }
}
