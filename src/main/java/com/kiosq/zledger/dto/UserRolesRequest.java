package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.enums.UserRole;
import jakarta.validation.constraints.NotEmpty;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Role lengkap pengguna setelah perubahan (menggantikan yang lama).
 *
 * @param locations lokasi untuk role yang terikat lokasi, mis. {@code {"STORE_STAFF": ["<id>"]}}
 */
public record UserRolesRequest(
        @NotEmpty(message = "Minimal satu role wajib diisi") Set<UserRole> roles,
        Map<UserRole, Set<UUID>> locations) {
}
