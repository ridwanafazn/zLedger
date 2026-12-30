package com.kiosq.zledger.franchise;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** @param endsOn hari pertama perjanjian ini tidak berlaku lagi; {@code null} berarti masih berlaku */
public record AgreementResponse(UUID id, UUID locationId, BigDecimal royaltyPercent, LocalDate startsOn,
                                LocalDate endsOn, String note, String createdBy, Instant createdAt) {
}
