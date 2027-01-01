package com.kiosq.zledger.franchise;

import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.service.FeePolicy;
import com.kiosq.zledger.service.LocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Royalti dari perjanjian waralaba. Batas periode pencairan dalam UTC, sedangkan perjanjian berganti tengah malam WIB.
 */
@Component
@RequiredArgsConstructor
class RoyaltyPolicy implements FeePolicy {

    private final AgreementRepository repository;
    private final LocationService locations;

    @Override
    public Optional<BigDecimal> percentFor(String merchantId, LocalDateTime periodStart, LocalDateTime periodEnd) {
        List<AgreementResponse> touched = locations.byMerchant(merchantId).stream()
                .flatMap(store -> repository.of(store.id()).stream())
                .filter(agreement -> Documents.startOf(agreement.startsOn()).isBefore(periodEnd)
                        && (agreement.endsOn() == null || Documents.startOf(agreement.endsOn()).isAfter(periodStart)))
                .toList();
        if (touched.isEmpty()) {
            return Optional.empty();
        }
        AgreementResponse latest = touched.getFirst();
        if (Documents.startOf(latest.startsOn()).isAfter(periodStart)) {
            throw new IllegalArgumentException("Royalti toko ini berubah pada " + latest.startsOn()
                    + ". Buat pencairan terpisah untuk sebelum dan sesudah tanggal itu");
        }
        return Optional.of(latest.royaltyPercent());
    }
}
