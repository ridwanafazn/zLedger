package com.kiosq.zledger.inventory;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Satu-satunya pintu modul lain ke stok (ADR-007, ADR-011). Hanya modul ini yang mengubah stok.
 */
public interface StockPort {

    /** Sampai jumlah ini stok disebut menipis di rak pembeli. Batas pengisian ulang diatur per barang di reorder_rules. */
    int LOW = 10;

    enum MovementType { INITIAL, SALE, RETURN, RECEIPT, TRANSFER_OUT, TRANSFER_IN, ADJUSTMENT, RECALL, EXPIRED }

    /**
     * Satu baris dokumen sumber. {@code sourceType + sourceId + sourceLine} hanya bisa menggerakkan stok satu barang
     * di satu lokasi sekali.
     *
     * @param lotId batch yang masuk atau keluar. {@code null}: barang masuk tanpa batch, atau barang keluar yang
     *              batch-nya dipilih di sini, yang paling cepat kedaluwarsa lebih dulu (FEFO)
     */
    record Movement(UUID locationId, String sku, MovementType type, int delta,
                    String sourceType, String sourceId, String sourceLine, String actor, UUID lotId) {

        public Movement(UUID locationId, String sku, MovementType type, int delta,
                        String sourceType, String sourceId, String sourceLine, String actor) {
            this(locationId, sku, type, delta, sourceType, sourceId, sourceLine, actor, null);
        }
    }

    /** Bagian satu pergerakan dari satu batch, selalu positif. {@code lotId} kosong bila batch-nya tidak diketahui. */
    record Share(UUID lotId, int quantity) {
    }

    /** @param blocked ditarik atau sudah lewat tanggal kedaluwarsa, jadi tidak boleh dijual atau dikirim */
    record Lot(UUID id, String sku, String code, LocalDate expiresOn, boolean blocked) {
    }

    /**
     * Batch dengan kode ini, dibuat bila belum ada.
     *
     * @throws com.kiosq.zledger.infrastructure.ResourceConflictException bila kode itu sudah tercatat dengan tanggal
     *         lain, atau batch-nya sedang ditarik
     */
    Lot lot(String sku, String code, LocalDate expiresOn);

    Map<UUID, Lot> lots(Collection<UUID> ids);

    /** @param replayed {@code true} bila baris ini sudah pernah dicatat dan stok tidak berubah lagi */
    record Posted(UUID locationId, String sku, int balanceAfter, List<Share> shares, boolean replayed) {
    }

    /** Mencatat semua baris dalam satu transaksi, atau tidak sama sekali. */
    List<Posted> post(List<Movement> movements);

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
    void reserve(UUID orderId, UUID locationId, List<Need> needs);

    /** Pesanan dibayar: stok yang ditahan tidak lagi bisa kedaluwarsa. */
    void commit(UUID orderId);

    /** Pesanan batal atau kedaluwarsa: semua stok yang ditahan bisa dijual lagi. */
    void release(UUID orderId);

    /** Sebagian barang batal sebelum diserahkan: stok yang ditahan untuknya dilepas. */
    void releasePortions(UUID orderId, List<Portion> portions);

    /** Barang keluar dari rak: stok yang ditahan menjadi penjualan. */
    void fulfil(UUID orderId, String actor);

    /** Barang yang sudah diserahkan kembali ke rak. {@code sourceId} mencegah pengembalian yang sama dicatat dua kali. */
    void takeBack(UUID orderId, String sourceId, List<Portion> portions, String actor);

    /** SKU barang satuan yang dijual di lokasi ini, termasuk yang sedang habis. */
    Set<String> assortment(UUID locationId);

    /** Stok yang bisa dijual per lokasi lalu per SKU. Barang yang tidak dijual di sana tidak ikut. */
    Map<UUID, Map<String, Integer>> available(Collection<String> skus);

    Map<String, Integer> available(UUID locationId, Collection<String> skus);

    /** Batch yang sedang di jalan. Diisi modul pembelian, yang memiliki pengirimannya. */
    interface Transit {

        record Load(UUID transferId, String transferNumber, UUID fromId, UUID toId, int quantity) {
        }

        List<Load> carrying(UUID lotId);
    }

    /** Nomor pesanan untuk pelacakan batch. Diisi modul pesanan. */
    interface OrderNumbers {

        Map<UUID, String> numbers(Collection<UUID> orderIds);
    }
}
