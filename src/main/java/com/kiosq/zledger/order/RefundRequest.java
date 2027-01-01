package com.kiosq.zledger.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Pengajuan pengembalian sebagian atau semua barang.
 */
public record RefundRequest(
        @NotBlank(message = "Alasan wajib diisi")
        @Size(max = 255, message = "Alasan maksimal 255 karakter") String reason,
        @NotEmpty(message = "Pilih minimal satu barang")
        @Size(max = 50, message = "Maksimal 50 jenis barang") @Valid List<@NotNull Item> items) {

    public record Item(@NotBlank(message = "SKU wajib diisi") String sku,
                       @Min(value = 1, message = "Jumlah minimal 1") int quantity) {
    }
}
