package com.kiosq.zledger.domain.enums;

/**
 * Role aplikasi. Role menentukan tindakan; untuk role yang terikat lokasi,
 * {@code user_role_locations} menentukan tempatnya.
 */
public enum UserRole {
    ADMIN,
    CUSTOMER,
    STORE_STAFF,
    DC_STAFF,
    PROCUREMENT,
    FRANCHISE_OWNER,
    /** Digantikan {@link #FRANCHISE_OWNER}. Tidak bisa diberikan lagi; dihapus di V18. */
    MERCHANT;

    /** Jenis lokasi yang wajib dipasangkan, atau {@code null} bila role tidak terikat lokasi. */
    public LocationType locationType() {
        return switch (this) {
            case STORE_STAFF, FRANCHISE_OWNER -> LocationType.STORE;
            case DC_STAFF -> LocationType.DC;
            default -> null;
        };
    }

    /** Role yang berbelanja, jadi butuh dompet. */
    public boolean shops() {
        return this == CUSTOMER || this == MERCHANT;
    }
}
