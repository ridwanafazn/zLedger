package com.kiosq.zledger.domain.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Payload topik {@code catalog-events}, versi 1: keadaan produk setelah berubah. Kuncinya {@code sku}.
 *
 * @param version    naik setiap perubahan; pembaca membuang yang lebih lama dari yang sudah ia punya
 * @param components SKU isi paket, kosong untuk barang satuan
 */
public record ProductChangedEvent(String sku, long version, String name, String category, String unit,
                                  BigDecimal price, String kind, String status, List<String> components,
                                  Instant occurredAt) {

    public static final String TOPIC = "catalog-events";
    public static final String TYPE = "PRODUCT_CHANGED";
}
