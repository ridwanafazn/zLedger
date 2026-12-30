package com.kiosq.zledger.procurement;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.procurement.ReplenishmentRepository.Rule;
import com.kiosq.zledger.procurement.ReplenishmentRepository.Suggestion;
import com.kiosq.zledger.service.LocationService;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Usulan isi ulang dari aturan minimum dan target.
 * <p>
 * Setiap perhitungan membaca keadaan sekarang, bukan isi event-nya. Karena itu event ganda, terlambat, atau hilang tidak
 * bisa membuat usulan yang salah; pemeriksaan berkala menutup yang terlewat.
 */
@Service
@RequiredArgsConstructor
class ReplenishmentService {

    private final ReplenishmentRepository repository;
    private final PurchaseOrderService purchases;
    private final PurchaseOrderRepository purchaseRepository;
    private final TransferService transfers;
    private final SupplierService suppliers;
    private final SupplierRepository supplierRepository;
    private final StockPort stock;
    private final CatalogPort catalog;
    private final LocationService locations;
    private final TransactionTemplate transaction;

    @Transactional
    public void evaluate(UUID locationId, String sku) {
        Optional<Rule> found = repository.lockRule(locationId, sku);
        if (found.isEmpty()) {
            repository.obsolete(locationId, sku);
            return;
        }
        int available = stock.available(locationId, List.of(sku)).getOrDefault(sku, 0);
        int incoming = repository.pending(locationId, sku).getOrDefault(sku, 0);
        int quantity = needed(found.get(), available, incoming);
        if (quantity > 0) {
            repository.suggest(locationId, sku, quantity, available, incoming);
        } else {
            repository.obsolete(locationId, sku);
        }
    }

    /**
     * Mencocokkan semua aturan. Hanya yang usulannya berubah yang ditulis, jadi putaran tanpa perubahan murah.
     *
     * @return jumlah barang yang dihitung ulang
     */
    int evaluateAll() {
        int changed = 0;
        for (UUID locationId : repository.ruledLocations()) {
            List<Rule> rules = repository.rules(locationId);
            Map<String, Integer> available = stock.available(locationId, rules.stream().map(Rule::sku).toList());
            Map<String, Integer> pending = repository.pending(locationId, null);
            Map<String, Integer> open = repository.open(locationId);
            for (Rule rule : rules) {
                int quantity = needed(rule, available.getOrDefault(rule.sku(), 0), pending.getOrDefault(rule.sku(), 0));
                if (quantity != open.getOrDefault(rule.sku(), 0)) {
                    transaction.executeWithoutResult(status -> evaluate(locationId, rule.sku()));
                    changed++;
                }
            }
        }
        return changed;
    }

    static int needed(Rule rule, int available, int incoming) {
        int position = available + incoming;
        return position <= rule.min() ? rule.target() - position : 0;
    }

    @Transactional
    public List<ReorderRuleResponse> save(ReorderRequest.Rule rule, String actor) {
        if (rule.target() <= rule.min()) {
            throw new IllegalArgumentException("Target harus lebih besar dari batas minimum");
        }
        Goods.names(catalog, List.of(rule.sku()));
        LocationResponse place = locations.get(rule.locationId(), false);
        if ("STORE".equals(place.type())) {
            if (rule.sourceDcId() == null || rule.supplierId() != null) {
                throw new IllegalArgumentException("Toko diisi ulang dari pusat distribusi");
            }
            if (!"DC".equals(locations.get(rule.sourceDcId(), false).type())) {
                throw new IllegalArgumentException("Sumbernya harus pusat distribusi");
            }
        } else {
            if (rule.supplierId() == null || rule.sourceDcId() != null) {
                throw new IllegalArgumentException("Pusat distribusi diisi ulang dari supplier");
            }
            suppliers.requireActive(rule.supplierId());
        }
        repository.save(rule, actor);
        evaluate(rule.locationId(), rule.sku());
        return rules(rule.locationId());
    }

    @Transactional
    public void delete(UUID locationId, String sku) {
        repository.delete(locationId, sku);
        repository.obsolete(locationId, sku);
    }

    @Transactional(readOnly = true)
    public List<ReorderRuleResponse> rules(UUID locationId) {
        List<Rule> rules = repository.rules(locationId);
        Map<String, CatalogPort.Item> items = catalog.items(rules.stream().map(Rule::sku).toList());
        Map<UUID, String> sources = sources(rules);
        return rules.stream().map(rule -> new ReorderRuleResponse(rule.locationId(), rule.sku(),
                items.containsKey(rule.sku()) ? items.get(rule.sku()).name() : rule.sku(), rule.min(), rule.target(),
                rule.sourceDcId(), rule.supplierId(), sources.getOrDefault(sourceOf(rule), ""))).toList();
    }

    /** Membuat permintaan kirim atau draf pembelian. Usulan yang sama tidak bisa diterima dua kali. */
    @Transactional
    public SuggestionResponse accept(UUID id, Integer quantity, String actor) {
        Suggestion suggestion = find(id);
        // Urutan kunci sama dengan evaluate: aturan dulu, baru usulannya.
        Rule rule = repository.lockRule(suggestion.locationId(), suggestion.sku()).orElseThrow(() ->
                new ResourceConflictException("Aturan isi ulang barang ini sudah dihapus"));
        // Jumlahnya bisa berubah selama menunggu kunci.
        suggestion = find(id);
        int amount = quantity == null ? suggestion.quantity() : quantity;
        String type;
        UUID result;
        String key = "restock-" + id;
        if (rule.sourceDcId() != null) {
            type = "TRANSFER";
            result = transfers.create(new TransferRequest.Create(rule.sourceDcId(), rule.locationId(), "Usulan restock",
                    List.of(new TransferRequest.Line(rule.sku(), amount))), actor, key).id();
        } else {
            type = "PURCHASE_ORDER";
            long cost = purchaseRepository.lastCost(rule.supplierId(), rule.sku());
            result = purchases.create(new PurchaseOrderRequest.Create(rule.supplierId(), rule.locationId(), null,
                    "Usulan restock", List.of(new PurchaseOrderRequest.Line(rule.sku(), amount, cost))), actor, key).id();
        }
        if (!repository.decide(id, "ACCEPTED", type, result, actor)) {
            throw decided();
        }
        return views(List.of(find(id))).getFirst();
    }

    @Transactional
    public SuggestionResponse dismiss(UUID id, String actor) {
        find(id);
        if (!repository.decide(id, "DISMISSED", null, null, actor)) {
            throw decided();
        }
        return views(List.of(find(id))).getFirst();
    }

    @Transactional(readOnly = true)
    public PageResponse<SuggestionResponse> search(String status, UUID locationId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        return PageResponse.of(views(repository.search(status, locationId, safePage, safeSize)),
                repository.count(status, locationId), safePage, safeSize);
    }

    private List<SuggestionResponse> views(List<Suggestion> suggestions) {
        Map<String, CatalogPort.Item> items = catalog.items(
                suggestions.stream().map(Suggestion::sku).distinct().toList());
        Map<UUID, LocationResponse> places = locations.byId(
                suggestions.stream().map(Suggestion::locationId).collect(Collectors.toSet()));
        Map<String, Rule> rules = new HashMap<>();
        places.keySet().forEach(place -> repository.rules(place).forEach(rule ->
                rules.put(place + ":" + rule.sku(), rule)));
        Map<UUID, String> sources = sources(rules.values().stream().toList());
        return suggestions.stream().map(s -> {
            LocationResponse place = places.get(s.locationId());
            Rule rule = rules.get(s.locationId() + ":" + s.sku());
            return new SuggestionResponse(s.id(), s.locationId(), place == null ? "" : place.name(),
                    place == null ? "" : place.type(), s.sku(),
                    items.containsKey(s.sku()) ? items.get(s.sku()).name() : s.sku(), s.quantity(), s.available(),
                    s.incoming(), rule == null ? "" : sources.getOrDefault(sourceOf(rule), ""), s.status(),
                    s.resultType(), s.resultId(), s.decidedBy(), s.createdAt());
        }).toList();
    }

    private Map<UUID, String> sources(List<Rule> rules) {
        Map<UUID, String> names = new HashMap<>();
        Set<UUID> dcs = rules.stream().map(Rule::sourceDcId).filter(Objects::nonNull).collect(Collectors.toSet());
        locations.byId(dcs).forEach((id, dc) -> names.put(id, dc.name()));
        Set<UUID> ids = rules.stream().map(Rule::supplierId).filter(Objects::nonNull).collect(Collectors.toSet());
        supplierRepository.find(ids).forEach((id, supplier) -> names.put(id, supplier.name()));
        return names;
    }

    private static UUID sourceOf(Rule rule) {
        return rule.sourceDcId() == null ? rule.supplierId() : rule.sourceDcId();
    }

    private Suggestion find(UUID id) {
        return repository.find(id).orElseThrow(() -> new EntityNotFoundException("Usulan tidak ditemukan: " + id));
    }

    private static ResourceConflictException decided() {
        return new ResourceConflictException("Usulan ini sudah diputuskan atau tidak berlaku lagi. Muat ulang halaman");
    }
}
