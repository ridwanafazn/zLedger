package com.kiosq.zledger.order;

import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.ServiceUnavailableException;
import com.kiosq.zledger.service.LocationPort;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Pengembalian per barang (ADR-009): pembeli mengajukan, admin memutuskan.
 */
@Service
@RequiredArgsConstructor
class RefundService {

    private final OrderRepository repository;
    private final OrderSagas sagas;
    private final OrderViews views;
    private final LocationPort locations;

    @Transactional
    public RefundResponse request(UUID orderId, String ownerId, String key, RefundRequest request) {
        OrderRepository.Order order = OrderService.owned(repository.lock(orderId), orderId, ownerId);
        Map<String, Integer> wanted = new HashMap<>();
        for (RefundRequest.Item item : request.items()) {
            if (wanted.put(item.sku(), item.quantity()) != null) {
                throw new IllegalArgumentException("Satu barang hanya boleh satu baris: " + item.sku());
            }
        }
        Optional<OrderRepository.Refund> earlier = repository.findRefundByKey(orderId, key);
        if (earlier.isPresent()) {
            RefundResponse view = view(earlier.get());
            if (!view.items().stream().collect(Collectors.toMap(RefundResponse.Item::sku,
                    RefundResponse.Item::quantity)).equals(wanted)) {
                throw new IdempotencyRejectedException("Kunci idempotency ini sudah dipakai untuk pengajuan lain");
            }
            return view;
        }
        order.status().requireRefundable();
        List<OrderRepository.Refund> refunds = repository.refunds(List.of(orderId));
        if (refunds.stream().anyMatch(refund -> RefundResponse.REQUESTED.equals(refund.status()))) {
            throw new ResourceConflictException("Masih ada pengajuan pengembalian yang menunggu keputusan");
        }

        List<OrderRepository.Item> items = repository.items(List.of(orderId)).get(orderId);
        Map<UUID, Integer> quantities = quantities(items, wanted);
        OrderMath.Refund earlierTotal = refunds.stream()
                .filter(refund -> RefundResponse.COMPLETED.equals(refund.status()))
                .map(refund -> new OrderMath.Refund(refund.idr(), refund.points(), refund.subsidy()))
                .reduce(new OrderMath.Refund(0, 0, 0), (a, b) -> new OrderMath.Refund(
                        a.idr() + b.idr(), a.points() + b.points(), a.subsidy() + b.subsidy()));
        // Selama pengajuan ini menunggu, tidak ada pengembalian lain, jadi nilainya tetap sampai diputuskan.
        OrderMath.Refund value = OrderMath.cumulative(items.stream()
                        .map(item -> item.line(quantities.getOrDefault(item.id(), 0))).toList(),
                order.total(), order.paidPoints()).minus(earlierTotal);
        if (value.total() <= 0) {
            throw new IllegalArgumentException("Tidak ada uang yang bisa dikembalikan untuk barang ini");
        }

        OrderRepository.Refund refund = new OrderRepository.Refund(UUID.randomUUID(), orderId,
                RefundResponse.REQUESTED, request.reason().trim(), value.idr(), value.points(), value.subsidy(), 0,
                null, ownerId, null, null, null, null);
        repository.insertRefund(refund, key);
        quantities.forEach((itemId, quantity) ->
                repository.insertRefundItem(new OrderRepository.RefundItem(refund.id(), itemId, quantity, false)));
        return view(find(refund.id()));
    }

    private static Map<UUID, Integer> quantities(List<OrderRepository.Item> items, Map<String, Integer> wanted) {
        Map<String, OrderRepository.Item> bySku = items.stream()
                .collect(Collectors.toMap(OrderRepository.Item::sku, Function.identity()));
        Map<UUID, Integer> quantities = new HashMap<>();
        wanted.forEach((sku, quantity) -> {
            OrderRepository.Item item = bySku.get(sku);
            if (item == null) {
                throw new IllegalArgumentException("Barang ini tidak ada di pesanan: " + sku);
            }
            if (quantity > item.quantity() - item.refunded()) {
                throw new IllegalArgumentException(item.name() + " yang bisa dikembalikan tinggal "
                        + (item.quantity() - item.refunded()));
            }
            quantities.put(item.id(), quantity);
        });
        return quantities;
    }

    public RefundResponse approve(UUID refundId, String actor, RefundDecision decision) {
        UUID orderId = find(refundId).orderId();
        String storeOwner = locations.get(repository.find(orderId).orElseThrow().locationId(), true).merchantId();
        boolean done = sagas.execute(orderId, order -> {
            OrderRepository.Refund refund = find(refundId);
            if (RefundResponse.COMPLETED.equals(refund.status())) {
                return null;
            }
            requireOpen(refund);
            order.status().requireRefundable();
            List<String> restock = repository.items(List.of(orderId)).get(orderId).stream()
                    .map(OrderRepository.Item::sku).filter(decision::restocks).toList();
            return sagas.begin(orderId, Saga.Kind.REFUND,
                    new Saga.Refund(refundId, storeOwner, actor, note(decision), restock));
        });
        if (!done) {
            throw new ServiceUnavailableException("Pengembaliannya sedang diproses. Muat ulang sebentar lagi", true, null);
        }
        return view(find(refundId));
    }

    public RefundResponse reject(UUID refundId, String actor, RefundDecision decision) {
        sagas.execute(find(refundId).orderId(), order -> {
            OrderRepository.Refund refund = find(refundId);
            if (!RefundResponse.REJECTED.equals(refund.status())) {
                requireOpen(refund);
                repository.decide(refundId, RefundResponse.REJECTED, actor, note(decision), null, 0);
            }
            return null;
        });
        return view(find(refundId));
    }

    @Transactional(readOnly = true)
    public PageResponse<RefundResponse> list(String status, int page, int size) {
        return views.refundPage(status, OrderService.page(page), OrderService.size(size));
    }

    private OrderRepository.Refund find(UUID refundId) {
        return repository.findRefund(refundId)
                .orElseThrow(() -> new EntityNotFoundException("Pengajuan tidak ditemukan: " + refundId));
    }

    private RefundResponse view(OrderRepository.Refund refund) {
        return views.refunds(List.of(refund)).getFirst();
    }

    private static void requireOpen(OrderRepository.Refund refund) {
        if (!RefundResponse.REQUESTED.equals(refund.status())) {
            throw new ResourceConflictException("Pengajuan ini sudah diputuskan");
        }
    }

    private static String note(RefundDecision decision) {
        return decision.note() == null || decision.note().isBlank() ? null : decision.note().trim();
    }
}
