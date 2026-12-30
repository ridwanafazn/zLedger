package com.kiosq.zledger.procurement;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Isian pengiriman. */
final class TransferRequest {

    private TransferRequest() {
    }

    record Create(@NotNull UUID fromId, @NotNull UUID toId, @Size(max = 255) String note,
                  @NotEmpty @Size(max = 200) List<@Valid @NotNull Line> items) {
    }

    record Line(@NotBlank @Size(max = 64) String sku, @NotNull @Min(1) @Max(1_000_000) Integer quantity) {
    }

    /** Barang yang tidak disebut dianggap tidak dikirim. */
    record Dispatch(@NotEmpty @Size(max = 200) List<@Valid @NotNull Line> items) {
    }

    /** Semua baris muatan harus dihitung, termasuk yang tidak sampai (0). */
    record Receive(@NotEmpty @Size(max = 1000) List<@Valid @NotNull Counted> loads) {
    }

    record Counted(@NotNull Integer lineNo, @NotNull @Min(0) @Max(1_000_000) Integer received) {
    }
}
