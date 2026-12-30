package com.kiosq.zledger.procurement;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Isian pesanan pembelian dan penerimaannya. */
final class PurchaseOrderRequest {

    private PurchaseOrderRequest() {
    }

    record Create(@NotNull UUID supplierId, @NotNull UUID dcId, LocalDate expectedOn, @Size(max = 255) String note,
                  @NotEmpty @Size(max = 200) List<@Valid @NotNull Line> items) {
    }

    /** Menggantikan isi draf. */
    record Update(LocalDate expectedOn, @Size(max = 255) String note,
                  @NotEmpty @Size(max = 200) List<@Valid @NotNull Line> items) {
    }

    /** @param unitCost rupiah bulat; 0 hanya boleh selama masih draf */
    record Line(@NotBlank @Size(max = 64) String sku, @NotNull @Min(1) @Max(1_000_000) Integer quantity,
                @NotNull @Min(0) @Max(1_000_000_000) Long unitCost) {
    }

    record Receipt(@Size(max = 64) String deliveryNote,
                   @NotEmpty @Size(max = 200) List<@Valid @NotNull ReceiptLine> lines) {
    }

    /** Satu batch dari satu barang. Kode batch wajib bila ada yang diterima, alasan wajib bila ada yang ditolak. */
    record ReceiptLine(@NotBlank @Size(max = 64) String sku, @Size(max = 64) String lotCode, LocalDate expiresOn,
                       @NotNull @Min(0) @Max(1_000_000) Integer accepted,
                       @NotNull @Min(0) @Max(1_000_000) Integer rejected,
                       @Size(max = 255) String rejectReason) {
    }
}
