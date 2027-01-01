package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.enums.LocationType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Toko atau pusat distribusi baru. Akun penerima pembayaran toko dibuat server dari kodenya. */
public record LocationCreateRequest(
        @NotNull @Pattern(regexp = "[a-z0-9-]{3,32}", message = "3 sampai 32 karakter: huruf kecil, angka, dan strip")
        String code,
        @NotNull LocationType type,
        @NotBlank @Size(max = 128) String name,
        @NotBlank @Size(max = 64) String city,
        @Size(max = 255) String address,
        @Pattern(regexp = "OWNED|FRANCHISE") String ownership) {
}
