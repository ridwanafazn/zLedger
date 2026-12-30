package com.kiosq.zledger.controller;

import com.kiosq.zledger.dto.UserRolesRequest;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.TemporaryPasswordResponse;
import com.kiosq.zledger.dto.UserCreateRequest;
import com.kiosq.zledger.dto.UserResponse;
import com.kiosq.zledger.dto.UserStatusRequest;
import com.kiosq.zledger.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.UUID;

/**
 * Manajemen user (khusus ADMIN).
 */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Tag(name = "User", description = "Manajemen user aplikasi (ADMIN)")
public class UserController {

    private final UserService userService;

    @PostMapping
    @Operation(summary = "Buat user", description = "Membuat user dengan role tertentu (ADMIN).")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "User dibuat"),
            @ApiResponse(responseCode = "409", description = "Username/email sudah dipakai")
    })
    public ResponseEntity<UserResponse> create(
            @Valid @RequestBody UserCreateRequest request,
            @RequestHeader("X-Idempotency-Key") String idempotencyKey) {

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(userService.create(request, idempotencyKey));
    }

    @GetMapping
    @Operation(summary = "Cari user", description = "Daftar user dengan filter role/status/teks + pagination (ADMIN).")
    public ResponseEntity<PageResponse<UserResponse>> search(
            @Parameter(description = "Filter role, mis. STORE_STAFF")
            @RequestParam(required = false) String role,

            @Parameter(description = "Filter status aktif")
            @RequestParam(required = false) Boolean enabled,

            @Parameter(description = "Pencarian pada username/email/nama")
            @RequestParam(required = false) String q,

            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        return ResponseEntity.ok(userService.search(parseRole(role), enabled, q, page, size));
    }

    @GetMapping("/{userId}")
    @Operation(summary = "Detail user")
    public ResponseEntity<UserResponse> get(@PathVariable UUID userId) {
        return ResponseEntity.ok(userService.getById(userId));
    }

    @PatchMapping("/{userId}/status")
    @Operation(summary = "Aktifkan/nonaktifkan user",
            description = "Menonaktifkan user akan langsung mencabut refresh token dan access token aktifnya.")
    public ResponseEntity<UserResponse> updateStatus(
            @PathVariable UUID userId,
            @Valid @RequestBody UserStatusRequest request,
            @Parameter(hidden = true) Authentication authentication) {

        return ResponseEntity.ok(
                userService.updateStatus(userId, request.getEnabled(), authentication.getName()));
    }

    @PutMapping("/{userId}/roles")
    @Operation(summary = "Ganti role dan lokasi",
            description = "Menggantikan seluruh role lama. STORE_STAFF dan DC_STAFF wajib punya lokasi yang sesuai, "
                    + "FRANCHISE_OWNER wajib punya toko waralaba. Access token lama langsung tidak berlaku.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Role diganti"),
            @ApiResponse(responseCode = "400", description = "Lokasi tidak cocok, atau akun sendiri"),
            @ApiResponse(responseCode = "404", description = "User tidak ditemukan")
    })
    public ResponseEntity<UserResponse> updateRoles(
            @PathVariable UUID userId,
            @Valid @RequestBody UserRolesRequest request,
            @Parameter(hidden = true) Authentication authentication) {
        return ResponseEntity.ok(userService.updateRoles(userId, request, authentication.getName()));
    }

    @PostMapping("/{userId}/password-reset")
    @Operation(summary = "Reset password",
            description = "Membuat password sementara yang hanya ditampilkan sekali dan mencabut semua sesi user. " +
                    "User harus membuat password baru sebelum bisa masuk. Tidak idempoten: setiap panggilan " +
                    "menghasilkan password sementara baru.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Password sementara dibuat"),
            @ApiResponse(responseCode = "400", description = "Admin mencoba me-reset akunnya sendiri"),
            @ApiResponse(responseCode = "404", description = "User tidak ditemukan")
    })
    public ResponseEntity<TemporaryPasswordResponse> resetPassword(
            @PathVariable UUID userId,
            @Parameter(hidden = true) Authentication authentication) {

        return ResponseEntity.ok(userService.resetPassword(userId, authentication.getName()));
    }

    private UserRole parseRole(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UserRole.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(String.format(
                    "Nilai role tidak valid: '%s'. Pilihan: %s",
                    raw, Arrays.toString(UserRole.values())));
        }
    }
}
