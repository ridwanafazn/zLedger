package com.kiosq.zledger.inventory;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** Isian opname. */
final class StockCountRequest {

    private StockCountRequest() {
    }

    record Open(@NotNull UUID locationId) {
    }

    record Line(@NotBlank @Size(max = 64) String sku, @NotNull @Min(0) @Max(1_000_000) Integer counted) {
    }

    record Decision(@Size(max = 255) String note) {
    }
}
