package com.kiosq.zledger.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

/**
 * Mendaftarkan toko atau pusat distribusi untuk integration test. Checkout menolak toko yang tidak terdaftar.
 */
public final class TestStores {

    private TestStores() {
    }

    /** Toko waralaba dengan {@code ledgerOwnerId} sebagai penerima pembayaran. */
    public static UUID register(JdbcTemplate jdbc, String ledgerOwnerId) {
        jdbc.update("""
                INSERT INTO locations (code, type, name, city, ownership, ledger_owner_id)
                VALUES (?, 'STORE', 'Toko uji', 'Subang', 'FRANCHISE', ?)
                ON CONFLICT DO NOTHING
                """, "uji-" + UUID.randomUUID().toString().substring(0, 13), ledgerOwnerId);
        return jdbc.queryForObject("SELECT id FROM locations WHERE ledger_owner_id = ?", UUID.class, ledgerOwnerId);
    }

    public static UUID registerDc(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
                INSERT INTO locations (code, type, name, city) VALUES (?, 'DC', 'DC uji', 'Karawang') RETURNING id
                """, UUID.class, "dc-" + UUID.randomUUID().toString().substring(0, 13));
    }
}
