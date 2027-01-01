package com.kiosq.zledger.order;

import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.service.LocationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Menyusun jawaban API dari baris pesanan, dengan satu kueri per jenis data untuk satu halaman.
 */
@Component
@RequiredArgsConstructor
class OrderViews {

    private static final Set<OrderStatus> HANDED_OVER = Set.of(OrderStatus.OUT_FOR_DELIVERY, OrderStatus.COMPLETED);

    private final OrderRepository repository;
    private final LocationPort locations;
    private final SagaRepository sagas;

    OrderResponse one(OrderRepository.Order order) {
        return views(List.of(order), repository.history(order.id())).getFirst();
    }

    PageResponse<OrderResponse> page(OrderRepository.Filter filter) {
        return page(views(repository.search(filter), null), repository.count(filter), filter.page(), filter.size());
    }

    PageResponse<RefundResponse> refundPage(String status, int page, int size) {
        return page(refunds(repository.searchRefunds(status, page, size)), repository.countRefunds(status), page, size);
    }

    List<RefundResponse> refunds(List<OrderRepository.Refund> refunds) {
        Set<UUID> orderIds = refunds.stream().map(OrderRepository.Refund::orderId).collect(Collectors.toSet());
        return refunds(refunds, repository.findAll(orderIds), repository.items(orderIds));
    }

    private List<OrderResponse> views(List<OrderRepository.Order> orders, List<OrderResponse.Step> history) {
        Map<UUID, OrderRepository.Order> byId = orders.stream()
                .collect(Collectors.toMap(OrderRepository.Order::id, Function.identity()));
        Map<UUID, List<OrderRepository.Item>> items = repository.items(byId.keySet());
        Map<UUID, List<RefundResponse>> refunds = refunds(repository.refunds(byId.keySet()), byId, items).stream()
                .collect(Collectors.groupingBy(RefundResponse::orderId));
        Map<UUID, LocationResponse> stores = locations.byId(
                orders.stream().map(OrderRepository.Order::locationId).collect(Collectors.toSet()));
        Map<UUID, Saga.Kind> running = sagas.running(byId.keySet());
        return orders.stream().map(order -> {
            LocationResponse store = stores.get(order.locationId());
            return new OrderResponse(order.id(), order.number(), order.ownerId(), order.status(),
                    order.status().nextInStore(order.fulfillment()),
                    new OrderResponse.Store(order.locationId(), store == null ? "" : store.name(),
                            store == null ? "" : store.city()),
                    order.fulfillment(), order.address(), order.subtotal(), order.discount(), order.total(),
                    order.paidIdr(), order.paidPoints(), OrderMath.points(order.paidIdr()), order.paymentId(),
                    order.expiresAt(), order.createdAt(),
                    items.getOrDefault(order.id(), List.of()).stream().map(item -> new OrderResponse.Item(item.id(),
                            item.sku(), item.name(), item.unitPrice(), item.quantity(), item.discount(),
                            item.refunded())).toList(),
                    refunds.getOrDefault(order.id(), List.of()), history, running.containsKey(order.id()));
        }).toList();
    }

    private List<RefundResponse> refunds(List<OrderRepository.Refund> refunds, Map<UUID, OrderRepository.Order> orders,
                                         Map<UUID, List<OrderRepository.Item>> items) {
        if (refunds.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<OrderRepository.RefundItem>> lines =
                repository.refundItems(refunds.stream().map(OrderRepository.Refund::id).toList());
        return refunds.stream().map(refund -> {
            OrderRepository.Order order = orders.get(refund.orderId());
            Map<UUID, OrderRepository.Item> byId = items.get(order.id()).stream()
                    .collect(Collectors.toMap(OrderRepository.Item::id, Function.identity()));
            return new RefundResponse(refund.id(), order.id(), order.number(), order.ownerId(), refund.status(),
                    refund.reason(), refund.idr(), refund.points(), refund.subsidy(), refund.pointsRevoked(),
                    refund.transactionId(), refund.requestedBy(), refund.decidedBy(), refund.note(),
                    HANDED_OVER.contains(order.status()), refund.createdAt(), refund.decidedAt(),
                    lines.getOrDefault(refund.id(), List.of()).stream().map(line -> {
                        OrderRepository.Item item = byId.get(line.itemId());
                        return new RefundResponse.Item(item.sku(), item.name(), line.quantity(), line.restock());
                    }).toList());
        }).toList();
    }

    private static <T> PageResponse<T> page(List<T> content, long total, int page, int size) {
        int pages = (int) ((total + size - 1) / size);
        return PageResponse.<T>builder().content(content)
                .page(PageResponse.PageMetadata.builder()
                        .number(page).size(size).totalElements(total).totalPages(pages)
                        .first(page == 0).last(page + 1 >= pages).numberOfElements(content.size()).build())
                .build();
    }
}
