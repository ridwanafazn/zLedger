package com.kiosq.zledger.infrastructure.db;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Component;

import java.util.Collections;

/**
 * Yang tidak bisa ditulis sama di PostgreSQL dan Oracle (ADR-015). Kueri lain di modul inventory, pembelian, dan aset
 * memakai SQL yang diterima keduanya.
 */
@Component
@RequiredArgsConstructor
public class Dialect {

    private static final int EXCLUSIVE = 6;
    private static final int SHARED = 4;

    private final JdbcOperations jdbc;
    private Boolean oracle;

    /**
     * Baris yang sudah ada dibiarkan. Menunggu bila baris yang sama sedang ditulis transaksi lain.
     *
     * @param index nama primary key atau unique index yang boleh bentrok
     * @return 0 bila barisnya sudah ada
     */
    public int insertIfAbsent(String table, String index, String columns, Object... values) {
        String marks = String.join(", ", Collections.nCopies(values.length, "?"));
        String insert = " INTO " + table + " (" + columns + ") VALUES (" + marks + ")";
        return jdbc.update(isOracle()
                ? "INSERT /*+ IGNORE_ROW_ON_DUPKEY_INDEX(" + table + ", " + index + ") */" + insert
                : "INSERT" + insert + " ON CONFLICT DO NOTHING", values);
    }

    /** Menyeri pekerjaan bernama sama sampai transaksi selesai. */
    public void lock(String name) {
        lock(name, EXCLUSIVE, "pg_advisory_xact_lock");
    }

    /** Dibagi dengan pemegang {@code lockShared} lain; menunggu {@link #lock} dengan nama yang sama. */
    public void lockShared(String name) {
        lock(name, SHARED, "pg_advisory_xact_lock_shared");
    }

    /** Mengubah kolom teks menjadi tipe id di database ini. */
    public String uuid(String column) {
        return isOracle() ? "HEXTORAW(REPLACE(" + column + ", '-'))" : "cast(" + column + " AS uuid)";
    }

    private void lock(String name, int oracleMode, String postgresFunction) {
        if (!isOracle()) {
            jdbc.query("SELECT " + postgresFunction + "(hashtextextended(?, 0))", rs -> null, name);
            return;
        }
        // 4 = sudah dipegang transaksi ini. Dua nama dengan sidik sama hanya saling menunggu, tidak salah.
        jdbc.update("""
                DECLARE
                    result INTEGER := DBMS_LOCK.REQUEST(?, ?, 10, TRUE);
                BEGIN
                    IF result NOT IN (0, 4) THEN
                        RAISE_APPLICATION_ERROR(-20054, 'Kunci tidak didapat, kode ' || result);
                    END IF;
                END;
                """, name.hashCode() & 0x3FFFFFFF, oracleMode);
    }

    private boolean isOracle() {
        if (oracle == null) {
            oracle = jdbc.execute((ConnectionCallback<Boolean>) connection ->
                    connection.getMetaData().getDatabaseProductName().startsWith("Oracle"));
        }
        return oracle;
    }
}
