package com.kiosq.zledger.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * Produk baru. Dengan {@code components} produk menjadi paket satu tingkat.
 */
public record ProductCreateRequest(
        @NotNull @Pattern(regexp = SKU, message = "3 sampai 64 karakter: huruf kecil, angka, dan strip") String sku,
        @NotBlank @Size(max = 160) String name,
        @NotNull @Pattern(regexp = CATEGORIES, message = "kategori tidak dikenal") String category,
        @NotBlank @Size(max = 32) String unit,
        @NotNull @Positive @DecimalMax("1000000000") @Digits(integer = 10, fraction = 0) BigDecimal price,
        @Size(max = 512) String imageUrl,
        @Pattern(regexp = FITS) String imageFit,
        @Size(max = 20) List<@Valid @NotNull Part> components) {

    static final String SKU = "[a-z0-9-]{3,64}";
    static final String CATEGORIES = "Sembako|Minuman|Makanan|Snack|Perawatan";
    static final String FITS = "COVER|TOP|CONTAIN";

    public record Part(@NotNull @Pattern(regexp = SKU) String sku, @NotNull @Min(1) @Max(100) Integer quantity) {
    }
}
