package com.kiosq.zledger.infrastructure.security;

import com.kiosq.zledger.domain.enums.UserRole;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Daftar user <b>seed</b> yang dimuat dari konfigurasi.
 * <p>
 * Sejak Fase H, sumber kebenaran user adalah tabel {@code app_users}. Konfigurasi
 * ini hanya dipakai {@link UserBootstrap} untuk membuat user demo saat database
 * masih kosong; tidak lagi dipakai untuk autentikasi.
 */
@ConfigurationProperties(prefix = "app.security")
public record SecurityUsersProperties(List<User> users) {

    /**
     * @param locations kode toko/DC untuk role yang terikat lokasi, mis. {@code {FRANCHISE_OWNER: [toko-001]}}
     * @param readOnly  akun hanya bisa melihat; nilainya disamakan setiap aplikasi dinyalakan
     */
    public record User(String username, String password, List<String> roles,
                       Map<UserRole, List<String>> locations, boolean readOnly) {
    }
}
