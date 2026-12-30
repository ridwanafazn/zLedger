package com.kiosq.zledger.procurement;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Isian supplier. */
final class SupplierRequest {

    private SupplierRequest() {
    }

    record Create(@NotNull @Pattern(regexp = "[a-z0-9-]{3,32}", message = "3-32 huruf kecil, angka, atau tanda hubung") String code,
                  @NotBlank @Size(max = 128) String name,
                  @Size(max = 128) String contact,
                  @NotNull @Min(0) @Max(365) Integer leadTimeDays) {
    }

    /** Menggantikan semua isian kecuali kode. */
    record Update(@NotBlank @Size(max = 128) String name,
                  @Size(max = 128) String contact,
                  @NotNull @Min(0) @Max(365) Integer leadTimeDays,
                  @NotNull @Pattern(regexp = "ACTIVE|INACTIVE") String status,
                  @NotNull Long version) {
    }
}
