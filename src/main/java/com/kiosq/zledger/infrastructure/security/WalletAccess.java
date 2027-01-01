package com.kiosq.zledger.infrastructure.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

/**
 * Aturan kepemilikan dompet: {@code ownerId} harus sama dengan username yang login,
 * kecuali untuk ADMIN. Dipanggil di controller, sebelum service dan cache idempotency.
 */
public final class WalletAccess {

    private WalletAccess() {
    }

    public static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
    }

    /** Mengelola katalog dan lokasi. */
    public static boolean isProcurement(Authentication authentication) {
        return isAdmin(authentication) || (authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_PROCUREMENT".equals(authority.getAuthority())));
    }

    public static boolean canAccess(Authentication authentication, String ownerId) {
        return isAdmin(authentication)
                || (authentication != null && authentication.getName().equals(ownerId));
    }

    public static void requireOwner(Authentication authentication, String ownerId) {
        if (!canAccess(authentication, ownerId)) {
            throw new AccessDeniedException("Dompet ini bukan milik Anda");
        }
    }
}
