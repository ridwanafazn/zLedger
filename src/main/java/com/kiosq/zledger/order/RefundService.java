package com.kiosq.zledger.order;

import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.service.LocationService;
import com.kiosq.zledger.service.OrderLedger;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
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
    private final OrderService orders;
    private final OrderViews views;
    private final StockPort stock;
    private final OrderLedger ledger;
    private final LocationService locations;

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

    @Transactional
    public RefundResponse approve(UUID refundId, String actor, RefundDecision decision) {
        OrderRepository.Order order = lockOrderOf(refundId);
        OrderRepository.Refund refund = find(refundId);
        if (RefundResponse.COMPLETED.equals(refund.status())) {
            return view(refund);
        }
        requireOpen(refund);
        order.status().requireRefundable();

        Map<UUID, OrderRepository.Item> items = repository.items(List.of(order.id())).get(order.id()).stream()
                .collect(Collectors.toMap(OrderRepository.Item::id, Function.identity()));
        List<OrderRepository.RefundItem> lines = repository.refundItems(List.of(refundId)).get(refundId);
        returnStock(order, refundId, items, lines, actor, decision);
        for (OrderRepository.RefundItem line : lines) {
            repository.addRefunded(line.itemId(), line.quantity());
        }

        OrderLedger.Refunded posted = ledger.refundOrder(new OrderLedger.Refund(refundId, order.number(),
                order.paymentId(), order.ownerId(), locations.get(order.locationId(), true).merchantId(),
                BigDecimal.valueOf(refund.idr()), BigDecimal.valueOf(refund.points()),
                BigDecimal.valueOf(refund.subsidy())));
        repository.decide(refundId, RefundResponse.COMPLETED, actor, note(decision), posted.transactionId(),
                posted.pointsRevoked().longValueExact());

        boolean everything = repository.items(List.of(order.id())).get(order.id()).stream()
                .allMatch(item -> item.refunded() == item.quantity());
        if (everything) {
            repository.setStatus(order.id(), OrderStatus.REFUNDED);
            repository.addHistory(order.id(), order.status(), OrderStatus.REFUNDED, actor, null);
        }
        orders.publish(OrderEvent.REFUNDED, repository.find(order.id()).orElseThrow(), refundId);
        return view(find(refundId));
    }

    private void returnStock(OrderRepository.Order order, UUID refundId, Map<UUID, OrderRepository.Item> items,
                             List<OrderRepository.RefundItem> lines, String actor, RefundDecision decision) {
        if (order.status() != OrderStatus.COMPLETED) {
            stock.releasePortions(order.id(), portions(items, lines));
            return;
        }
        List<OrderRepository.RefundItem> restocked = lines.stream()
                .filter(line -> decision.restocks(items.get(line.itemId()).sku())).toList();
        restocked.forEach(line -> repository.setRestock(refundId, line.itemId()));
        stock.takeBack(order.id(), refundId.toString(), portions(items, restocked), actor);
    }

    private static List<StockPort.Portion> portions(Map<UUID, OrderRepository.Item> items,
                                                    List<OrderRepository.RefundItem> lines) {
        return lines.stream().map(line -> new StockPort.Portion(line.itemId(), line.quantity(),
                items.get(line.itemId()).quantity())).toList();
    }

    @Transactional
    public RefundResponse reject(UUID refundId, String actor, RefundDecision decision) {
        lockOrderOf(refundId);
        OrderRepository.Refund refund = find(refundId);
        if (RefundResponse.REJECTED.equals(refund.status())) {
            return view(refund);
        }
        requireOpen(refund);
        repository.decide(refundId, RefundResponse.REJECTED, actor, note(decision), null, 0);
        return view(find(refundId));
    }

    @Transactional(readOnly = true)
    public PageResponse<RefundResponse> list(String status, int page, int size) {
        return views.refundPage(status, OrderService.page(page), OrderService.size(size));
    }

    /** Semua keputusan mengunci pesanannya lebih dulu, lalu membaca ulang pengajuannya. */
    private OrderRepository.Order lockOrderOf(UUID refundId) {
        return repository.lock(find(refundId).orderId()).orElseThrow();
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
