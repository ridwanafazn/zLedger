package com.kiosq.zledger.service;

import com.kiosq.zledger.domain.enums.LocationType;
import com.kiosq.zledger.dto.LocationResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pintu modul lain ke data lokasi dan penugasan petugas. Anotasinya dipakai bila modulnya berjalan di service lain
 * (ADR-013).
 */
public interface LocationPort {

    /** Lokasi aktif yang nama, kode, atau kotanya memuat {@code q}. */
    @GetExchange("/internal/locations")
    List<LocationResponse> active(@RequestParam LocationType type, @RequestParam(required = false) String q);

    @GetExchange("/internal/locations/{id}")
    LocationResponse get(@PathVariable UUID id, @RequestParam boolean includeInactive);

    /** Termasuk yang sudah tutup. */
    @PostExchange("/internal/locations/lookup")
    Map<UUID, LocationResponse> byId(@RequestBody Collection<UUID> ids);

    /** Penugasan {@code ROLE:id-lokasi} milik satu akun. */
    @GetExchange("/internal/grants")
    Set<String> grants(@RequestParam String username);

    default void requireActive(UUID id) {
        get(id, false);
    }
}
