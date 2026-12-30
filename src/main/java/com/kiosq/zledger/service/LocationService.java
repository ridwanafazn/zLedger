package com.kiosq.zledger.service;

import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.entities.Location;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.LocationType;
import com.kiosq.zledger.dto.LocationCreateRequest;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.LocationUpdateRequest;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.repository.LocationRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Toko dan pusat distribusi.
 */
@Service
@RequiredArgsConstructor
public class LocationService {

    private final LocationRepository locationRepository;
    private final AccountRepository accountRepository;

    @Transactional(readOnly = true)
    public List<LocationResponse> list(LocationType type, String city) {
        return locationRepository.findActive(type, city == null || city.isBlank() ? null : city.trim()).stream()
                .map(LocationResponse::of)
                .toList();
    }

    /** Lokasi aktif yang nama, kode, atau kotanya memuat {@code q}. */
    @Transactional(readOnly = true)
    public List<LocationResponse> active(LocationType type, String q) {
        return locationRepository.search(type, Location.ACTIVE, like(q), exact(q), PageRequest.of(0, Integer.MAX_VALUE))
                .map(LocationResponse::of).getContent();
    }

    /** @param status {@code null} berarti semua status */
    @Transactional(readOnly = true)
    public PageResponse<LocationResponse> search(LocationType type, String status, String q, int page, int size) {
        Page<Location> found = locationRepository.search(type, status, like(q), exact(q),
                PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
        return PageResponse.<LocationResponse>builder()
                .content(found.getContent().stream().map(LocationResponse::of).toList())
                .page(PageResponse.PageMetadata.builder()
                        .number(found.getNumber()).size(found.getSize())
                        .totalElements(found.getTotalElements()).totalPages(found.getTotalPages())
                        .first(found.isFirst()).last(found.isLast())
                        .numberOfElements(found.getNumberOfElements()).build())
                .build();
    }

    @Transactional(readOnly = true)
    public LocationResponse get(UUID id, boolean includeInactive) {
        return locationRepository.findById(id)
                .filter(location -> includeInactive || Location.ACTIVE.equals(location.getStatus()))
                .map(LocationResponse::of)
                .orElseThrow(() -> notFound(id));
    }

    @Transactional(readOnly = true)
    public void requireActive(UUID id) {
        if (!locationRepository.existsByIdAndStatus(id, Location.ACTIVE)) {
            throw notFound(id);
        }
    }

    /** Toko penerima pembayaran ini, termasuk yang sudah tutup. */
    @Transactional(readOnly = true)
    public Optional<LocationResponse> byMerchant(String merchantId) {
        return locationRepository.findByLedgerOwnerId(merchantId).map(LocationResponse::of);
    }

    /** Termasuk yang sudah tutup. */
    @Transactional(readOnly = true)
    public Map<UUID, LocationResponse> byId(Collection<UUID> ids) {
        return locationRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Location::getId, LocationResponse::of));
    }

    @Transactional(readOnly = true)
    public Set<UUID> existing(Collection<UUID> ids) {
        return locationRepository.findAllById(ids).stream().map(Location::getId).collect(Collectors.toSet());
    }

    @Transactional
    public LocationResponse create(LocationCreateRequest request) {
        boolean store = request.type() == LocationType.STORE;
        String ownership = request.ownership() == null ? "OWNED" : request.ownership();
        if (!store && Location.FRANCHISE.equals(ownership)) {
            throw new IllegalArgumentException("Pusat distribusi tidak bisa diwaralabakan");
        }
        if (locationRepository.findByCode(request.code()).isPresent()) {
            throw new ResourceConflictException("Kode " + request.code() + " sudah dipakai lokasi lain");
        }
        Location location = locationRepository.saveAndFlush(Location.builder()
                .code(request.code()).type(request.type())
                .name(request.name().trim()).city(request.city().trim()).address(blankToNull(request.address()))
                .ownership(ownership)
                // Username berawalan store- ditolak saat pendaftaran, jadi akun ini tidak bisa diklaim orang.
                .ledgerOwnerId(store ? "store-" + request.code() : null)
                .build());
        if (store) {
            openAccounts(location);
        }
        return LocationResponse.of(location);
    }

    /** Dibuat sekarang, supaya pembayaran pertama yang datang bersamaan tidak berebut membuatnya. */
    private void openAccounts(Location store) {
        for (Currency currency : List.of(Currency.IDR, Currency.A_POIN)) {
            accountRepository.save(Account.builder()
                    .ownerId(store.getLedgerOwnerId()).accountName(store.getName() + " - " + currency)
                    .accountType(AccountType.REVENUE).currency(currency).balance(BigDecimal.ZERO)
                    .build());
        }
    }

    @Transactional
    public LocationResponse update(UUID id, LocationUpdateRequest request) {
        Location location = locationRepository.findById(id).orElseThrow(() -> notFound(id));
        if (!request.version().equals(location.getVersion())) {
            throw new ResourceConflictException("Lokasi ini baru saja diubah orang lain. Muat ulang lalu coba lagi");
        }
        if (request.name() != null) {
            location.setName(request.name().trim());
        }
        if (request.city() != null) {
            location.setCity(request.city().trim());
        }
        if (request.address() != null) {
            location.setAddress(blankToNull(request.address()));
        }
        if (request.status() != null) {
            location.setStatus(request.status());
        }
        return LocationResponse.of(locationRepository.saveAndFlush(location));
    }

    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Lokasi tidak ditemukan: " + id);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String exact(String q) {
        return q == null ? "" : q.trim();
    }

    private static String like(String q) {
        return "%" + exact(q).toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
