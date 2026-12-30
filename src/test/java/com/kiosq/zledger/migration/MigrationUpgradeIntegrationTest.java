package com.kiosq.zledger.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Database versi sekarang (V11) yang sudah berisi data dinaikkan ke versi terbaru, dan versi aplikasi
 * sebelumnya tetap bisa menulis setelahnya (rollback aplikasi tanpa rollback database).
 */
@Testcontainers
class MigrationUpgradeIntegrationTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

    @Test
    @DisplayName("V11 ke versi terbaru: event lama tetap punya tujuan, MERCHANT menjadi pemilik toko-001")
    void upgradesExistingData() {
        DataSource source = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("11").load().migrate();
        jdbc.execute("""
                INSERT INTO app_users (id, username, password_hash, version) VALUES
                    ('00000000-0000-0000-0000-00000000000a', 'merchant', 'x', 0),
                    ('00000000-0000-0000-0000-00000000000b', 'budi', 'x', 0);
                INSERT INTO app_user_roles (user_id, role) VALUES
                    ('00000000-0000-0000-0000-00000000000a', 'MERCHANT'),
                    ('00000000-0000-0000-0000-00000000000b', 'CUSTOMER');
                """);
        String oldInsert = """
                INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, attempts)
                VALUES (gen_random_uuid(), 'JOURNAL_TRANSACTION', ?, 'POINTS_AWARDED', '{}', 0)
                """;
        jdbc.update(oldInsert, "tx-lama");

        Flyway.configure().dataSource(source).load().migrate();

        Map<String, Object> event = jdbc.queryForMap("SELECT * FROM outbox_events");
        assertThat(event).containsEntry("topic", "loyalty-points-awarded").containsEntry("event_key", "tx-lama");
        assertThat(event.get("seq")).isNotNull();
        assertThat(jdbc.queryForList("""
                SELECT u.username || ':' || r.role FROM app_user_roles r JOIN app_users u ON u.id = r.user_id
                """, String.class)).containsExactlyInAnyOrder(
                "merchant:MERCHANT", "merchant:FRANCHISE_OWNER", "merchant:CUSTOMER", "budi:CUSTOMER");
        assertThat(jdbc.queryForList("""
                SELECT l.ledger_owner_id FROM user_role_locations g JOIN locations l ON l.id = g.location_id
                """, String.class)).isEqualTo(List.of("merch-001"));

        // Rak toko lama tidak boleh kosong setelah dinaikkan, dan stoknya punya riwayat.
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM stock_balances b JOIN stock_movements m USING (location_id, sku)
                  JOIN locations l ON l.id = b.location_id JOIN products p ON p.sku = b.sku
                 WHERE l.ledger_owner_id = 'merch-001' AND b.on_hand = m.quantity_delta AND p.kind = 'SIMPLE'
                """, Long.class)).isEqualTo(10);

        // Versi aplikasi sebelumnya masih bisa menulis.
        jdbc.update(oldInsert, "tx-rollback");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events", Long.class)).isEqualTo(2);
    }
}
