package com.kiosq.zledger.procurement;

import com.kiosq.zledger.infrastructure.db.Dialect;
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
    private final Dialect dialect;

    /** @return kosong bila kodenya sudah dipakai */
    Optional<SupplierResponse> insert(SupplierRequest.Create request, String contact) {
        UUID id = UUID.randomUUID();
        return dialect.insertIfAbsent("suppliers", "uk_suppliers_code", "id, code, name, contact, lead_time_days",
                id, request.code(), request.name().trim(), contact, request.leadTimeDays()) == 1
                ? Optional.of(find(List.of(id)).get(id)) : Optional.empty();
    }

    /** @return kosong bila versinya sudah lewat atau supplier tidak ada */
    Optional<SupplierResponse> update(UUID id, SupplierRequest.Update request, String contact) {
        return jdbc.sql("UPDATE suppliers SET name = ?, contact = ?, lead_time_days = ?, status = ?, version = version + 1"
                        + " WHERE id = ? AND version = ?")
                .params(request.name().trim(), contact, request.leadTimeDays(), request.status(), id, request.version())
                .update() == 1 ? Optional.of(find(List.of(id)).get(id)) : Optional.empty();
    }

    Map<UUID, SupplierResponse> find(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM suppliers WHERE id IN (:ids)").param("ids", ids)
                .query(SupplierResponse.class).list().stream()
                .collect(Collectors.toMap(SupplierResponse::id, Function.identity()));
    }

    List<SupplierResponse> list(boolean activeOnly) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM suppliers"
                        + (activeOnly ? " WHERE status = 'ACTIVE'" : "") + " ORDER BY name, id")
                .query(SupplierResponse.class).list();
    }
}
