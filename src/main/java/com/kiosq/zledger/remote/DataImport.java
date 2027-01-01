package com.kiosq.zledger.remote;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Mengisi database service yang baru dipisah dari database asalnya, sekali, sebelum aplikasinya melayani apa pun
 * (ADR-013). Database asal hanya dibaca. Selama penyalinan, aplikasi lama harus sudah berhenti.
 */
@Configuration
@ConditionalOnProperty("app.import.url")
@Slf4j
class DataImport {

    private static final int BATCH = 500;

    @Bean
    FlywayMigrationStrategy migrateThenImport(DataSource target, Environment environment) {
        return flyway -> {
            flyway.migrate();
            ServiceRole role = ServiceRole.active(environment).orElseThrow();
            try (Connection to = target.getConnection()) {
                if (!empty(to, role.tables())) {
                    return;
                }
                try (Connection from = DriverManager.getConnection(environment.getRequiredProperty("app.import.url"),
                        environment.getProperty("app.import.username"),
                        environment.getProperty("app.import.password"))) {
                    copy(from, to, role.tables());
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("Data awal gagal disalin", ex);
            }
        };
    }

    private static boolean empty(Connection target, List<String> tables) throws SQLException {
        for (String table : tables) {
            if (count(target, table) > 0) {
                return false;
            }
        }
        return true;
    }

    private static void copy(Connection from, Connection to, List<String> tables) throws SQLException {
        from.setReadOnly(true);
        from.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        from.setAutoCommit(false);
        for (String table : tables) {
            restartIdentity(from, to, table);
        }
        // Semua tabel atau tidak sama sekali: penyalinan yang terputus diulang dari awal saat menyala lagi.
        to.setAutoCommit(false);
        try {
            for (String table : tables) {
                long copied = copyTable(from, to, table);
                if (copied != count(from, table)) {
                    throw new SQLException("Jumlah baris " + table + " tidak sama dengan asalnya");
                }
                log.info("{} baris {} disalin", copied, table);
            }
            to.commit();
        } catch (SQLException ex) {
            to.rollback();
            throw ex;
        } finally {
            to.setAutoCommit(true);
        }
    }

    private static long copyTable(Connection from, Connection to, String table) throws SQLException {
        List<String> columns = columns(to, table);
        List<String> known = columns(from, table);
        columns.retainAll(known);
        String names = String.join(", ", columns);
        String marks = columns.stream().map(column -> "?").collect(Collectors.joining(", "));
        long rows = 0;
        try (Statement read = from.createStatement();
             PreparedStatement write = to.prepareStatement(
                     "INSERT INTO " + table + " (" + names + ") VALUES (" + marks + ")")) {
            read.setFetchSize(BATCH);
            try (ResultSet source = read.executeQuery("SELECT " + names + " FROM " + table)) {
                while (source.next()) {
                    for (int i = 1; i <= columns.size(); i++) {
                        write.setObject(i, source.getObject(i));
                    }
                    write.addBatch();
                    if (++rows % BATCH == 0) {
                        write.executeBatch();
                    }
                }
                write.executeBatch();
            }
        }
        return rows;
    }

    /** Dijalankan sebelum menyalin, karena DDL di Oracle langsung menutup transaksi. */
    private static void restartIdentity(Connection from, Connection to, String table) throws SQLException {
        long next;
        try (Statement read = from.createStatement(); ResultSet source = read.executeQuery("""
                SELECT count(*) FROM information_schema.columns
                 WHERE table_schema = current_schema() AND table_name = '%s' AND is_identity = 'YES'
                """.formatted(table))) {
            source.next();
            if (source.getInt(1) == 0) {
                return;
            }
        }
        try (Statement read = from.createStatement();
             ResultSet source = read.executeQuery("SELECT coalesce(max(id), 0) + 1 FROM " + table)) {
            source.next();
            next = source.getLong(1);
        }
        boolean oracle = to.getMetaData().getDatabaseProductName().startsWith("Oracle");
        try (Statement change = to.createStatement()) {
            change.execute("ALTER TABLE " + table + (oracle
                    ? " MODIFY id GENERATED BY DEFAULT ON NULL AS IDENTITY (START WITH " + next + ")"
                    : " ALTER COLUMN id RESTART WITH " + next));
        }
    }

    private static List<String> columns(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet none = statement.executeQuery("SELECT * FROM " + table + " WHERE 1 = 0")) {
            ResultSetMetaData metadata = none.getMetaData();
            List<String> names = new ArrayList<>();
            for (int i = 1; i <= metadata.getColumnCount(); i++) {
                names.add(metadata.getColumnName(i).toLowerCase(Locale.ROOT));
            }
            return names;
        }
    }

    private static long count(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
