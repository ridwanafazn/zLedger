package com.alfagift.finledger.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Ganti password oleh pemilik akun. {@code currentPassword} boleh berupa password sementara dari admin.
 */
public record ChangePasswordRequest(
        @NotBlank(message = "Username wajib diisi")
        String username,

        @NotBlank(message = "Password sekarang wajib diisi")
        String currentPassword,

        @NotBlank(message = "Password baru wajib diisi")
        @Size(min = 8, max = 72, message = "Password 8-72 karakter")
        String newPassword) {

    /** Tanpa password, supaya tidak ikut tercatat di log. */
    @Override
    public String toString() {
        return "ChangePasswordRequest[username=" + username + "]";
    }
}
