package com.kiosq.zledger.dto;

/**
 * Password sementara hasil reset. Hanya dikirim sekali; server menyimpan hash-nya saja.
 */
public record TemporaryPasswordResponse(String username, String temporaryPassword) {

    /** Tanpa password, supaya tidak ikut tercatat di log. */
    @Override
    public String toString() {
        return "TemporaryPasswordResponse[username=" + username + "]";
    }
}
