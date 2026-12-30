package com.kiosq.zledger.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * Pesanan baru. Harga dihitung server; {@code expectedTotal} hanya pembanding dengan yang dilihat pembeli.
 */
public record OrderRequest(
        @NotNull(message = "Toko wajib dipilih") UUID locationId,
        @NotNull(message = "Cara terima wajib dipilih")
        @Pattern(regexp = "PICKUP|DELIVERY", message = "Cara terima harus PICKUP atau DELIVERY") String fulfillment,
        @Size(max = 255, message = "Alamat maksimal 255 karakter") String deliveryAddress,
        UUID voucherRedemptionId,
        @NotNull(message = "Total yang dilihat pembeli wajib diisi") Long expectedTotal,
        @NotEmpty(message = "Minimal satu barang")
        @Size(max = 50, message = "Maksimal 50 jenis barang") @Valid List<@NotNull Item> items) {

    public record Item(
            @NotBlank(message = "SKU wajib diisi") String sku,
            @Min(value = 1, message = "Jumlah minimal 1") @Max(value = 99, message = "Jumlah maksimal 99")
            int quantity) {
    }
}
