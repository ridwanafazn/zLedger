package com.kiosq.zledger.asset;

import com.kiosq.zledger.asset.AssetRepository.Asset;
import com.kiosq.zledger.asset.AssetRepository.EventType;
import com.kiosq.zledger.asset.AssetResponse.Status;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Riwayat tiap tabung LPG dan galon: di mana sekarang, dan siapa yang pernah memegangnya.
 */
@Service
@RequiredArgsConstructor
class AssetService {

    private final AssetRepository repository;
    private final LocationService locations;

    @Transactional
    public List<AssetResponse> register(AssetRequest.Register request, String actor) {
        locations.requireActive(request.locationId());
        Status status = request.filled() ? Status.FILLED : Status.EMPTY;
        Set<String> serials = normalized(request.serials());
        for (String serial : serials) {
            if (!repository.insert(serial, request.kind(), status, request.locationId())) {
                throw new ResourceConflictException("Nomor seri " + serial + " sudah terdaftar");
            }
            repository.record(serial, EventType.REGISTERED, null, request.locationId(), null, null, null, actor);
        }
        return views(serials.stream().map(serial -> repository.find(serial).orElseThrow()).toList());
    }

    /** Tabung isi keluar dan tabung kosong masuk dalam satu transaksi, atau tidak keduanya. */
    @Transactional
    public AssetResponse swap(AssetRequest.Swap raw, String actor, String key) {
        AssetRequest.Swap request = new AssetRequest.Swap(raw.locationId(), raw.customer().trim(),
                upper(raw.outSerial()), raw.inSerial() == null ? null : upper(raw.inSerial()));
        Map<String, Asset> assets = lock(request.inSerial() == null ? List.of(request.outSerial())
                : List.of(request.outSerial(), request.inSerial()));
        Asset out = assets.get(request.outSerial());
        UUID swapId = UUID.randomUUID();
        if (request.outSerial().equals(request.inSerial())) {
            throw new IllegalArgumentException("Tabung keluar dan masuk harus berbeda");
        }
        if (repository.insertSwap(swapId, request, actor, key).isEmpty()) {
            if (!repository.swapByKey(request.locationId(), key).equals(new AssetRepository.Swap(request.locationId(),
                    request.customer(), request.outSerial(), request.inSerial()))) {
                throw new IdempotencyRejectedException("X-Idempotency-Key ini sudah dipakai untuk penukaran lain");
            }
            return get(request.outSerial());
        }
        requireHere(out, request.locationId(), Status.FILLED);
        if (request.inSerial() != null) {
            Asset in = assets.get(request.inSerial());
            if (in.kind() != out.kind()) {
                throw new IllegalArgumentException("Jenis tabung masuk (" + in.kind() + ") berbeda dari yang keluar ("
                        + out.kind() + ")");
            }
            takeIn(in, request.locationId(), swapId, actor);
        }
        repository.place(out.serial(), Status.WITH_CUSTOMER, null, request.customer());
        repository.record(out.serial(), EventType.HANDED_OUT, request.locationId(), null, request.customer(), swapId,
                null, actor);
        return get(out.serial());
    }

    /** Pelanggan mengembalikan tabung tanpa mengambil gantinya. */
    @Transactional
    public AssetResponse takeIn(AssetRequest.TakeIn request, String actor) {
        String serial = upper(request.serial());
        Asset asset = lock(List.of(serial)).get(serial);
        if (asset.status() == Status.EMPTY && request.locationId().equals(asset.locationId())) {
            return get(serial);
        }
        takeIn(asset, request.locationId(), null, actor);
        return get(serial);
    }

    private void takeIn(Asset asset, UUID locationId, UUID swapId, String actor) {
        if (asset.status() != Status.WITH_CUSTOMER) {
            throw new ResourceConflictException("Tabung " + asset.serial() + " tidak sedang dipegang pelanggan");
        }
        repository.place(asset.serial(), Status.EMPTY, locationId, null);
        repository.record(asset.serial(), EventType.TAKEN_IN, null, locationId, asset.holder(), swapId, null, actor);
    }

    @Transactional
    public List<AssetResponse> refill(AssetRequest.Batch request, String actor) {
        Map<String, Asset> assets = lock(request.serials().stream().map(AssetService::upper).toList());
        for (Asset asset : assets.values()) {
            requireHere(asset, request.locationId(), Status.EMPTY);
            repository.place(asset.serial(), Status.FILLED, request.locationId(), null);
            repository.record(asset.serial(), EventType.REFILLED, request.locationId(), request.locationId(), null,
                    null, null, actor);
        }
        return reload(assets.keySet());
    }

    @Transactional
    public List<AssetResponse> move(AssetRequest.Move request, String actor) {
        if (request.fromId().equals(request.toId())) {
            throw new IllegalArgumentException("Lokasi asal dan tujuan harus berbeda");
        }
        locations.requireActive(request.toId());
        Map<String, Asset> assets = lock(request.serials().stream().map(AssetService::upper).toList());
        for (Asset asset : assets.values()) {
            requireHere(asset, request.fromId(), Status.FILLED, Status.EMPTY);
            repository.place(asset.serial(), asset.status(), request.toId(), null);
            repository.record(asset.serial(), EventType.MOVED, request.fromId(), request.toId(), null, null, null,
                    actor);
        }
        return reload(assets.keySet());
    }

    @Transactional
    public AssetResponse retire(AssetRequest.Retire request, String actor) {
        String serial = upper(request.serial());
        Asset asset = lock(List.of(serial)).get(serial);
        requireHere(asset, request.locationId(), Status.FILLED, Status.EMPTY);
        repository.place(serial, Status.RETIRED, asset.locationId(), null);
        repository.record(serial, EventType.RETIRED, asset.locationId(), null, null, null, request.note().trim(), actor);
        return get(serial);
    }

    @Transactional(readOnly = true)
    public AssetResponse get(String serial) {
        Asset asset = repository.find(upper(serial)).orElseThrow(() -> notFound(serial));
        List<AssetRepository.Event> events = repository.events(asset.serial());
        Set<UUID> ids = events.stream().flatMap(event -> Stream.of(event.fromId(), event.toId()))
                .filter(Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
        if (asset.locationId() != null) {
            ids.add(asset.locationId());
        }
        Map<UUID, LocationResponse> places = locations.byId(ids);
        return view(asset, places, events.stream().map(event -> new AssetResponse.Event(event.type().name(),
                name(places, event.fromId()), name(places, event.toId()), event.holder(), event.note(), event.actor(),
                event.at())).toList());
    }

    @Transactional(readOnly = true)
    public List<AssetSummary> summary(UUID locationId) {
        return repository.summary(locationId);
    }

    @Transactional(readOnly = true)
    public PageResponse<AssetResponse> search(UUID locationId, Status status, String serial, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        String prefix = serial == null || serial.isBlank() ? null : upper(serial).replaceAll("[^A-Z0-9-]", "");
        return PageResponse.of(views(repository.search(locationId, status, prefix, safePage, safeSize)),
                repository.count(locationId, status, prefix), safePage, safeSize);
    }

    private Map<String, Asset> lock(List<String> serials) {
        Map<String, Asset> assets = repository.lock(serials).stream()
                .collect(Collectors.toMap(Asset::serial, Function.identity()));
        for (String serial : serials) {
            if (!assets.containsKey(serial)) {
                throw notFound(serial);
            }
        }
        return assets;
    }

    private List<AssetResponse> reload(Set<String> serials) {
        return views(new TreeSet<>(serials).stream().map(serial -> repository.find(serial).orElseThrow()).toList());
    }

    private List<AssetResponse> views(List<Asset> assets) {
        Map<UUID, LocationResponse> places = locations.byId(assets.stream().map(Asset::locationId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        return assets.stream().map(asset -> view(asset, places, List.of())).toList();
    }

    private static AssetResponse view(Asset asset, Map<UUID, LocationResponse> places,
                                      List<AssetResponse.Event> events) {
        return new AssetResponse(asset.serial(), asset.kind(), asset.status(), asset.locationId(),
                name(places, asset.locationId()), asset.holder(), asset.updatedAt(), events);
    }

    private static String name(Map<UUID, LocationResponse> places, UUID id) {
        LocationResponse place = id == null ? null : places.get(id);
        return place == null ? null : place.name();
    }

    /** Tabung di lokasi lain dijawab sama, tanpa menyebut lokasinya. */
    private static void requireHere(Asset asset, UUID locationId, Status... expected) {
        if (!locationId.equals(asset.locationId()) || !List.of(expected).contains(asset.status())) {
            throw new ResourceConflictException("Tabung " + asset.serial() + " tidak ada di lokasi ini atau statusnya "
                    + "tidak sesuai. Periksa nomor serinya");
        }
    }

    private static Set<String> normalized(List<String> serials) {
        Set<String> unique = new TreeSet<>();
        for (String serial : serials) {
            if (!unique.add(upper(serial))) {
                throw new IllegalArgumentException("Nomor seri " + upper(serial) + " diisi dua kali");
            }
        }
        return unique;
    }

    private static String upper(String serial) {
        return serial.trim().toUpperCase(Locale.ROOT);
    }

    private static EntityNotFoundException notFound(String serial) {
        return new EntityNotFoundException("Nomor seri " + serial + " belum terdaftar");
    }
}
