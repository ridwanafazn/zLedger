package com.kiosq.zledger.catalog;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Perubahan produk; field {@code null} tidak diubah. {@code version} adalah versi yang dilihat pengubah, supaya dua
 * orang tidak saling menimpa. {@code imageUrl} kosong menghapus foto.
 */
public record ProductUpdateRequest(
        @NotNull Long version,
        @Size(min = 1, max = 160) @Pattern(regexp = ".*\\S.*") String name,
        @Pattern(regexp = ProductCreateRequest.CATEGORIES, message = "kategori tidak dikenal") String category,
        @Size(min = 1, max = 32) @Pattern(regexp = ".*\\S.*") String unit,
        @Positive @DecimalMax("1000000000") @Digits(integer = 10, fraction = 0) BigDecimal price,
        @Size(max = 512) String imageUrl,
        @Pattern(regexp = ProductCreateRequest.FITS) String imageFit,
        @Pattern(regexp = "ACTIVE|INACTIVE") String status) {
}
