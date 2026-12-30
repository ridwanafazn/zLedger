package com.kiosq.zledger.asset;

import com.kiosq.zledger.asset.AssetResponse.Kind;
import com.kiosq.zledger.asset.AssetResponse.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL tabung dan galon. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class AssetRepository {

    enum EventType { REGISTERED, HANDED_OUT, TAKEN_IN, MOVED, REFILLED, RETIRED }

    record Asset(String serial, Kind kind, Status status, UUID locationId, String holder, Instant updatedAt) {
    }

    record Event(EventType type, UUID fromId, UUID toId, String holder, String note, String actor, Instant at) {
    }

    record Swap(UUID locationId, String customer, String serialOut, String serialIn) {
    }

    private final JdbcClient jdbc;

    /** @return false bila nomor serinya sudah terdaftar */
    boolean insert(String serial, Kind kind, Status status, UUID locationId) {
        return jdbc.sql("""
                INSERT INTO serialized_assets (serial, kind, status, location_id) VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """).params(serial, kind.name(), status.name(), locationId).update() == 1;
    }

    /** Dikunci menurut nomor seri, supaya dua penukaran bersilang tidak saling menunggu. */
    List<Asset> lock(Collection<String> serials) {
        return jdbc.sql("SELECT * FROM serialized_assets WHERE serial = ANY(?) ORDER BY serial COLLATE \"C\" FOR UPDATE")
                .param(serials.toArray(String[]::new)).query(AssetRepository::asset).list();
    }

    Optional<Asset> find(String serial) {
        return jdbc.sql("SELECT * FROM serialized_assets WHERE serial = ?").param(serial)
                .query(AssetRepository::asset).optional();
    }

    void place(String serial, Status status, UUID locationId, String holder) {
        jdbc.sql("""
                UPDATE serialized_assets SET status = ?, location_id = ?, holder = ?, version = version + 1,
                       updated_at = now() WHERE serial = ?
                """).params(status.name(), locationId, holder, serial).update();
    }

    void record(String serial, EventType type, UUID fromId, UUID toId, String holder, UUID swapId, String note,
                String actor) {
        jdbc.sql("""
                INSERT INTO asset_events (serial, event_type, from_location_id, to_location_id, holder, swap_id, note, actor)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """).params(serial, type.name(), fromId, toId, holder, swapId, note, actor).update();
    }

    List<Event> events(String serial) {
        return jdbc.sql("SELECT * FROM asset_events WHERE serial = ? ORDER BY id DESC LIMIT 100").param(serial)
                .query((rs, n) -> new Event(EventType.valueOf(rs.getString("event_type")),
                        rs.getObject("from_location_id", UUID.class), rs.getObject("to_location_id", UUID.class),
                        rs.getString("holder"), rs.getString("note"), rs.getString("actor"),
                        rs.getTimestamp("created_at").toInstant())).list();
    }

    /** @return kosong bila kuncinya sudah dipakai */
    Optional<UUID> insertSwap(UUID id, AssetRequest.Swap swap, String actor, String key) {
        return jdbc.sql("""
                INSERT INTO asset_swaps (id, location_id, customer, serial_out, serial_in, actor, idempotency_key)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (location_id, idempotency_key) DO NOTHING RETURNING id
                """).params(id, swap.locationId(), swap.customer(), swap.outSerial(), swap.inSerial(), actor, key)
                .query(UUID.class).optional();
    }

    Swap swapByKey(UUID locationId, String key) {
        return jdbc.sql("""
                SELECT location_id, customer, serial_out, serial_in FROM asset_swaps
                 WHERE location_id = ? AND idempotency_key = ?
                """).params(locationId, key).query(Swap.class).single();
    }

    List<Asset> search(UUID locationId, Status status, String serial, int page, int size) {
        return filtered("SELECT *", locationId, status, serial, " ORDER BY serial LIMIT :size OFFSET :offset")
                .param("size", size).param("offset", (long) page * size).query(AssetRepository::asset).list();
    }

    long count(UUID locationId, Status status, String serial) {
        return filtered("SELECT count(*)", locationId, status, serial, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec filtered(String select, UUID locationId, Status status, String serial,
                                              String suffix) {
        JdbcClient.StatementSpec spec = jdbc.sql(select + " FROM serialized_assets WHERE location_id = :location"
                + (status == null ? "" : " AND status = :status")
                + (serial == null ? "" : " AND serial LIKE :serial") + suffix).param("location", locationId);
        if (status != null) {
            spec = spec.param("status", status.name());
        }
        return serial == null ? spec : spec.param("serial", serial + "%");
    }

    List<AssetSummary> summary(UUID locationId) {
        return jdbc.sql("""
                SELECT kind, status, count(*) AS count FROM serialized_assets
                 WHERE location_id = ? AND status <> 'RETIRED' GROUP BY kind, status ORDER BY kind, status DESC
                """).param(locationId).query((rs, n) -> new AssetSummary(Kind.valueOf(rs.getString("kind")),
                Status.valueOf(rs.getString("status")), rs.getLong("count"))).list();
    }

    private static Asset asset(ResultSet rs, int row) throws SQLException {
        return new Asset(rs.getString("serial"), Kind.valueOf(rs.getString("kind")),
                Status.valueOf(rs.getString("status")), rs.getObject("location_id", UUID.class),
                rs.getString("holder"), rs.getTimestamp("updated_at").toInstant());
    }
}
