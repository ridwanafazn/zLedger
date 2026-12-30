package com.kiosq.zledger.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Isian tabung dan galon. */
final class AssetRequest {

    private static final String SERIAL = "[A-Za-z0-9-]{4,32}";
    private static final String MESSAGE = "nomor seri 4-32 huruf, angka, atau tanda hubung";

    private AssetRequest() {
    }

    record Register(@NotNull UUID locationId, @NotNull AssetResponse.Kind kind, @NotNull Boolean filled,
                    @NotEmpty @Size(max = 100) List<@NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String> serials) {
    }

    /** @param inSerial tabung kosong yang dibawa pelanggan; {@code null} bila ia belum punya */
    record Swap(@NotNull UUID locationId, @NotBlank @Size(max = 64) String customer,
                @NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String outSerial,
                @Pattern(regexp = SERIAL, message = MESSAGE) String inSerial) {
    }

    record TakeIn(@NotNull UUID locationId, @NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String serial) {
    }

    record Batch(@NotNull UUID locationId,
                 @NotEmpty @Size(max = 100) List<@NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String> serials) {
    }

    record Move(@NotNull UUID fromId, @NotNull UUID toId,
                @NotEmpty @Size(max = 100) List<@NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String> serials) {
    }

    record Retire(@NotNull UUID locationId, @NotNull @Pattern(regexp = SERIAL, message = MESSAGE) String serial,
                  @NotBlank @Size(max = 255) String note) {
    }
}
