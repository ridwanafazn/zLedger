package com.kiosq.zledger.inventory;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pintu modul pembelian ke stok (ADR-007, ADR-011). Hanya modul ini yang mengubah stok. Modul pesanan dan belanja cukup
 * memakai {@link OrderStock}.
 */
public interface StockPort extends OrderStock {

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

    /** Batch yang sedang di jalan. Diisi modul pembelian, yang memiliki pengirimannya. */
    interface Transit {

        record Load(UUID transferId, String transferNumber, UUID fromId, UUID toId, int quantity) {
        }

        List<Load> carrying(UUID lotId);
    }
}
