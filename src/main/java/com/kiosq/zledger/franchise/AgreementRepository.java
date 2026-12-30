package com.kiosq.zledger.franchise;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * SQL perjanjian waralaba. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class AgreementRepository {

    private final JdbcClient jdbc;

    /** Terbaru lebih dulu. */
    List<AgreementResponse> of(UUID locationId) {
        return jdbc.sql("SELECT * FROM franchise_agreements WHERE location_id = ? ORDER BY starts_on DESC")
                .param(locationId).query((rs, n) -> {
                    Date ends = rs.getDate("ends_on");
                    return new AgreementResponse(rs.getObject("id", UUID.class),
                            rs.getObject("location_id", UUID.class), rs.getBigDecimal("royalty_percent"),
                            rs.getDate("starts_on").toLocalDate(), ends == null ? null : ends.toLocalDate(),
                            rs.getString("note"), rs.getString("created_by"),
                            rs.getTimestamp("created_at").toInstant());
                }).list();
    }

    void serialize(UUID locationId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("franchise:" + locationId)
                .query((rs, n) -> 0).single();
    }

    void end(UUID id, LocalDate on) {
        jdbc.sql("UPDATE franchise_agreements SET ends_on = ? WHERE id = ?").params(on, id).update();
    }

    void insert(AgreementRequest request, String note, String actor) {
        jdbc.sql("""
                INSERT INTO franchise_agreements (location_id, royalty_percent, starts_on, note, created_by)
                VALUES (?, ?, ?, ?, ?)
                """).params(request.locationId(), request.royaltyPercent(), request.startsOn(), note, actor).update();
    }
}
