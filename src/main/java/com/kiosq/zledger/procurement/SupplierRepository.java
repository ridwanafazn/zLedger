package com.kiosq.zledger.procurement;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * SQL supplier. Hanya dipakai di modul ini.
 */
@Repository
@RequiredArgsConstructor
class SupplierRepository {

    private static final String COLUMNS = "id, code, name, contact, lead_time_days, status, version";

    private final JdbcClient jdbc;

    /** @return kosong bila kodenya sudah dipakai */
    Optional<SupplierResponse> insert(SupplierRequest.Create request, String contact) {
        return jdbc.sql("INSERT INTO suppliers (code, name, contact, lead_time_days) VALUES (?, ?, ?, ?)"
                        + " ON CONFLICT (code) DO NOTHING RETURNING " + COLUMNS)
                .params(request.code(), request.name().trim(), contact, request.leadTimeDays())
                .query(SupplierResponse.class).optional();
    }

    /** @return kosong bila versinya sudah lewat atau supplier tidak ada */
    Optional<SupplierResponse> update(UUID id, SupplierRequest.Update request, String contact) {
        return jdbc.sql("UPDATE suppliers SET name = ?, contact = ?, lead_time_days = ?, status = ?, version = version + 1"
                        + " WHERE id = ? AND version = ? RETURNING " + COLUMNS)
                .params(request.name().trim(), contact, request.leadTimeDays(), request.status(), id, request.version())
                .query(SupplierResponse.class).optional();
    }

    Map<UUID, SupplierResponse> find(Collection<UUID> ids) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM suppliers WHERE id = ANY(?)").param(ids.toArray(UUID[]::new))
                .query(SupplierResponse.class).list().stream()
                .collect(Collectors.toMap(SupplierResponse::id, Function.identity()));
    }

    List<SupplierResponse> list(boolean activeOnly) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM suppliers WHERE NOT ? OR status = 'ACTIVE' ORDER BY name, id")
                .param(activeOnly).query(SupplierResponse.class).list();
    }
}
