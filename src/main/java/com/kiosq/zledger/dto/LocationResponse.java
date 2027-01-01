package com.kiosq.zledger.dto;

import com.kiosq.zledger.domain.entities.Location;

import java.util.UUID;

/**
 * Data umum satu toko atau pusat distribusi. {@code merchantId} adalah penerima pembayaran saat checkout, kosong
 * untuk pusat distribusi.
 */
public record LocationResponse(UUID id, String code, String type, String name, String city,
                               String address, String ownership, String merchantId, String status, Long version) {

    public static LocationResponse of(Location location) {
        return new LocationResponse(location.getId(), location.getCode(), location.getType().name(),
                location.getName(), location.getCity(), location.getAddress(), location.getOwnership(),
                location.getLedgerOwnerId(), location.getStatus(), location.getVersion());
    }
}
