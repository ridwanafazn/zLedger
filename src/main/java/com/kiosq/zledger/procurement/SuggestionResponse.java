package com.kiosq.zledger.procurement;

import java.time.Instant;
import java.util.UUID;

/**
 * Usulan isi ulang.
 *
 * @param available stok yang bisa dijual saat usulan dihitung
 * @param incoming  yang sudah diminta atau di jalan
 * @param resultId  pengiriman atau pesanan pembelian yang dibuat dari usulan ini
 */
public record SuggestionResponse(UUID id, UUID locationId, String locationName, String locationType, String sku,
                                 String name, int quantity, int available, int incoming, String sourceName,
                                 String status, String resultType, UUID resultId, String decidedBy, Instant createdAt) {
}
