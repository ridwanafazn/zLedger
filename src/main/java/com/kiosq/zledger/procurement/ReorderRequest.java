package com.kiosq.zledger.procurement;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** Isian aturan dan keputusan restock. */
final class ReorderRequest {

    private ReorderRequest() {
    }

    /** Toko diisi dari {@code sourceDcId}, pusat distribusi dari {@code supplierId}. */
    record Rule(@NotNull UUID locationId, @NotBlank @Size(max = 64) String sku,
                @NotNull @Min(0) @Max(1_000_000) Integer min, @NotNull @Min(1) @Max(1_000_000) Integer target,
                UUID sourceDcId, UUID supplierId) {
    }

    /** @param quantity {@code null} berarti sesuai usulan */
    record Accept(@Min(1) @Max(1_000_000) Integer quantity) {
    }
}
