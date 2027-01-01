package com.kiosq.zledger.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Perubahan lokasi; field {@code null} tidak diubah. Kode, jenis, kepemilikan, dan akun penerima pembayaran tetap,
 * karena dirujuk riwayat ledger dan penugasan.
 */
public record LocationUpdateRequest(
        @NotNull Long version,
        @Size(min = 1, max = 128) @Pattern(regexp = ".*\\S.*") String name,
        @Size(min = 1, max = 64) @Pattern(regexp = ".*\\S.*") String city,
        @Size(max = 255) String address,
        @Pattern(regexp = "ACTIVE|INACTIVE") String status) {
}
