package com.kiosq.zledger.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Stok awal beberapa barang di satu lokasi. */
public record StockOpeningRequest(@NotNull UUID locationId,
                                  @NotEmpty @Size(max = 100) List<@Valid @NotNull Line> items) {

    public record Line(@NotBlank @Size(max = 64) String sku, @NotNull @Min(1) @Max(1_000_000) Integer quantity) {
    }
}
