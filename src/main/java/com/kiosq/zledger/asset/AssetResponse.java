package com.kiosq.zledger.asset;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Satu tabung atau galon bernomor seri.
 *
 * @param holder pelanggan yang memegangnya, {@code null} bila ada di lokasi kita
 * @param events kosong di daftar
 */
public record AssetResponse(String serial, Kind kind, Status status, UUID locationId, String locationName,
                            String holder, Instant updatedAt, List<Event> events) {

    public enum Kind { LPG_3KG, LPG_5KG, LPG_12KG, GALON_19L }

    public enum Status { FILLED, EMPTY, WITH_CUSTOMER, RETIRED }

    public record Event(String type, String from, String to, String holder, String note, String actor, Instant at) {
    }
}
