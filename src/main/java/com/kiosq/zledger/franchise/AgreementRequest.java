package com.kiosq.zledger.franchise;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Perjanjian baru mengakhiri yang lama pada hari ia mulai berlaku. */
public record AgreementRequest(@NotNull UUID locationId,
                               @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal royaltyPercent,
                               @NotNull LocalDate startsOn,
                               @Size(max = 255) String note) {
}
