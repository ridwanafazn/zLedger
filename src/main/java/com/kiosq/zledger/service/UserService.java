package com.kiosq.zledger.service;

import com.kiosq.zledger.dto.UserRolesRequest;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.RegisterRequest;
import com.kiosq.zledger.dto.TemporaryPasswordResponse;
import com.kiosq.zledger.dto.UserCreateRequest;
import com.kiosq.zledger.dto.UserResponse;

import java.util.UUID;

/**
 * Use case manajemen user aplikasi.
 */
public interface UserService {

    /** Registrasi publik; role selalu CUSTOMER. */
    UserResponse register(RegisterRequest request);

    /** Membuat dompet IDR dan A_POIN yang belum ada, dengan saldo awal registrasi. */
    void openMissingWallets(String username);

    /** Mengganti role dan lokasi, lalu mencabut access token lama. */
    UserResponse updateRoles(UUID userId, UserRolesRequest request, String actorUsername);

    /** Pembuatan user oleh ADMIN dengan role bebas. */
    UserResponse create(UserCreateRequest request, String idempotencyKey);

    UserResponse getById(UUID userId);

    UserResponse getByUsername(String username);

    PageResponse<UserResponse> search(UserRole role, Boolean enabled, String query, int page, int size);

    /**
     * Mengaktifkan/menonaktifkan user.
     * <p>
     * Menonaktifkan akan mencabut refresh token dan menandai access token aktif
     * sebagai dicabut (Redis) sehingga akses berhenti seketika.
     */
    UserResponse updateStatus(UUID userId, boolean enabled, String actorUsername);

    /**
     * Mengganti password dengan password sementara buatan server dan mengeluarkan user dari semua perangkat.
     * User baru bisa masuk setelah membuat password sendiri.
     */
    TemporaryPasswordResponse resetPassword(UUID userId, String actorUsername);

    /**
     * Menyimpan password baru dan mencabut semua sesi lama. Pemanggil wajib sudah memeriksa password lama.
     */
    UserResponse changePassword(String username, String newPassword);
}
