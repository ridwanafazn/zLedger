package com.kiosq.zledger.inventory;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Stok untuk belanja dan pesanan. Modulnya bisa berjalan di service lain (ADR-013), jadi setiap perubahan aman diulang:
 * saga pesanan mengirimnya lagi bila jawabannya tidak sampai (ADR-014).
 */
public interface OrderStock {

    /** Sampai jumlah ini stok disebut menipis di rak pembeli. Batas pengisian ulang diatur per barang di reorder_rules. */
    int LOW = 10;

    /** Kebutuhan satu baris pesanan atas satu barang satuan; isi paket menjadi beberapa baris. */
    record Need(UUID orderItemId, String sku, int quantity) {
    }

    /** Sebagian dari satu baris pesanan: {@code part} dari {@code whole} yang dipesan. */
    record Portion(UUID orderItemId, int part, int whole) {
    }

    /**
     * Menahan stok untuk satu pesanan, semua barang atau tidak sama sekali.
     *
     * @throws InsufficientStockException bila satu barang kurang atau tidak dijual di lokasi ini
     */
    @PostExchange("/internal/stock/orders/{orderId}/reserve")
    void reserve(@PathVariable UUID orderId, @RequestParam UUID locationId, @RequestBody List<Need> needs);

    /** Pesanan sedang dibayar: stok yang ditahan menjadi milik pembeli. */
    @PostExchange("/internal/stock/orders/{orderId}/commit")
    void commit(@PathVariable UUID orderId);

    /** Pembayarannya ditolak: stok kembali ditahan seperti sebelum {@link #commit}. */
    @PostExchange("/internal/stock/orders/{orderId}/uncommit")
    void uncommit(@PathVariable UUID orderId);

    /** Pesanan batal atau kedaluwarsa: semua stok yang ditahan bisa dijual lagi. */
    @PostExchange("/internal/stock/orders/{orderId}/release")
    void release(@PathVariable UUID orderId);

    /** Sebagian barang batal sebelum diserahkan. {@code sourceId} mencegah pelepasan yang sama terjadi dua kali. */
    @PostExchange("/internal/stock/orders/{orderId}/release-portions")
    void releasePortions(@PathVariable UUID orderId, @RequestParam String sourceId, @RequestBody List<Portion> portions);

    /** Barang keluar dari rak: stok yang ditahan menjadi penjualan. */
    @PostExchange("/internal/stock/orders/{orderId}/fulfil")
    void fulfil(@PathVariable UUID orderId, @RequestParam String actor);

    /** Barang yang sudah diserahkan kembali ke rak. {@code sourceId} mencegah pengembalian yang sama dicatat dua kali. */
    @PostExchange("/internal/stock/orders/{orderId}/take-back")
    void takeBack(@PathVariable UUID orderId, @RequestParam String sourceId, @RequestBody List<Portion> portions,
                  @RequestParam String actor);

    /** SKU barang satuan yang dijual di lokasi ini, termasuk yang sedang habis. */
    @GetExchange("/internal/stock/locations/{locationId}/assortment")
    Set<String> assortment(@PathVariable UUID locationId);

    /** Stok yang bisa dijual per lokasi lalu per SKU. Barang yang tidak dijual di sana tidak ikut. */
    @PostExchange("/internal/stock/available")
    Map<UUID, Map<String, Integer>> available(@RequestBody Collection<String> skus);

    @PostExchange("/internal/stock/locations/{locationId}/available")
    Map<String, Integer> available(@PathVariable UUID locationId, @RequestBody Collection<String> skus);

    /** Nomor pesanan untuk pelacakan batch. Diisi modul pesanan. */
    interface OrderNumbers {

        @PostExchange("/internal/orders/numbers")
        Map<UUID, String> numbers(@RequestBody Collection<UUID> orderIds);
    }
}
