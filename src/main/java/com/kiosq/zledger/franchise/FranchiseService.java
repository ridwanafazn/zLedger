package com.kiosq.zledger.franchise;

import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.dto.AccountResponse;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.SettlementResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.service.AccountService;
import com.kiosq.zledger.service.LocationService;
import com.kiosq.zledger.service.SettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Perjanjian waralaba dan keuangan tokonya.
 */
@Service
@RequiredArgsConstructor
class FranchiseService {

    private final AgreementRepository repository;
    private final LocationService locations;
    private final SettlementService settlements;
    private final AccountService accounts;

    @Transactional
    public List<AgreementResponse> agree(AgreementRequest request, String actor) {
        requireFranchise(request.locationId());
        repository.serialize(request.locationId());
        List<AgreementResponse> earlier = repository.of(request.locationId());
        if (!earlier.isEmpty()) {
            AgreementResponse current = earlier.getFirst();
            // Yang sudah berjalan tidak bisa diubah ke belakang, karena mungkin sudah dipakai mencairkan.
            if (request.startsOn().isBefore(Documents.today()) || !request.startsOn().isAfter(current.startsOn())) {
                throw new ResourceConflictException("Perjanjian baru harus mulai hari ini atau sesudahnya, dan setelah "
                        + current.startsOn());
            }
            repository.end(current.id(), request.startsOn());
        }
        repository.insert(request, Documents.blankToNull(request.note()), actor);
        return repository.of(request.locationId());
    }

    /** Penjualan bulan berjalan menurut tanggal toko. */
    @Transactional(readOnly = true)
    public FranchiseStoreResponse store(UUID locationId) {
        LocationResponse store = requireFranchise(locationId);
        LocalDate since = Documents.today().withDayOfMonth(1);
        BigDecimal unsettled = accounts.searchAccounts(store.merchantId(), Currency.IDR.name(), null, null, 0, 1, null)
                .getContent().stream().map(AccountResponse::getBalance).findFirst().orElse(BigDecimal.ZERO);
        return new FranchiseStoreResponse(locationId, store.name(), store.city(), since,
                settlements.sales(store.merchantId(), Currency.IDR, Documents.startOf(since), LocalDateTime.now()),
                unsettled, repository.of(locationId));
    }

    @Transactional(readOnly = true)
    public PageResponse<SettlementResponse> settlements(UUID locationId, int page, int size) {
        return settlements.search(requireFranchise(locationId).merchantId(), null, page, size);
    }

    private LocationResponse requireFranchise(UUID locationId) {
        LocationResponse store = locations.get(locationId, true);
        if (!"FRANCHISE".equals(store.ownership())) {
            throw new IllegalArgumentException(store.name() + " bukan toko waralaba");
        }
        return store;
    }
}
