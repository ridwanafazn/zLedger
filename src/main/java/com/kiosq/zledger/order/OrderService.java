package com.kiosq.zledger.order;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.catalog.ProductResponse;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.Rupiah;
import com.kiosq.zledger.infrastructure.outbox.OutboxService;
import com.kiosq.zledger.inventory.InsufficientStockException;
import com.kiosq.zledger.inventory.StockPort;
import com.kiosq.zledger.service.CouponPort;
import com.kiosq.zledger.service.LocationService;
import com.kiosq.zledger.service.OrderLedger;
import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pesanan dua langkah: memesan menahan stok, membayar mendebit dompet (ADR-008).
 * <p>
 * Urutan kunci semua transaksi di sini: pesanan, voucher, stok, jurnal, akun.
 */
@Service
@RequiredArgsConstructor
class OrderService {

    /** Mencegah satu akun menahan stok banyak toko tanpa membayar. */
    static final int MAX_PENDING = 5;
    static final String SYSTEM = "sistem";

    /** Yang terlihat toko: pesanan yang belum dibayar bukan urusannya. */
    private static final Set<OrderStatus> IN_STORE = Set.of(OrderStatus.PAID, OrderStatus.PREPARING,
            OrderStatus.READY, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.COMPLETED, OrderStatus.REFUNDED);
    private static final Set<OrderStatus> FINISHED = Set.of(OrderStatus.COMPLETED, OrderStatus.REFUNDED);


    private final OrderRepository repository;
    private final OrderViews views;
    private final CatalogPort catalog;
    private final StockPort stock;
    private final CouponPort coupons;
    private final OrderLedger ledger;
    private final LocationService locations;
    private final OutboxService outbox;
    @Value("${app.order.payment-window:15m}")
    private Duration paymentWindow;

    @Transactional
    @Timed(value = "order.create", description = "Latency membuat pesanan")
    public OrderResponse create(String ownerId, String key, OrderRequest request) {
        String hash = Documents.fingerprint(request);
        repository.lockOwner(ownerId);
        Optional<OrderRepository.Order> earlier = repository.findByKey(ownerId, key);
        if (earlier.isPresent()) {
            if (!earlier.get().requestHash().equals(hash)) {
                throw new IdempotencyRejectedException("Kunci idempotency ini sudah dipakai untuk pesanan lain");
            }
            return views.one(earlier.get());
        }
        if (repository.countPending(ownerId) >= MAX_PENDING) {
            throw new ResourceConflictException("Masih ada " + MAX_PENDING
                    + " pesanan yang belum dibayar. Bayar atau batalkan dulu");
        }
        LocationResponse store = locations.get(request.locationId(), false);
        if (!"STORE".equals(store.type())) {
            throw new IllegalArgumentException(store.name() + " bukan toko");
        }

        UUID id = UUID.randomUUID();
        Map<String, ProductResponse> products = products(request.items());
        List<Long> amounts = request.items().stream()
                .map(item -> price(products.get(item.sku())) * item.quantity()).toList();
        long subtotal = amounts.stream().mapToLong(Long::longValue).sum();
        long discount = request.voucherRedemptionId() == null ? 0
                : coupons.claim(request.voucherRedemptionId(), ownerId, id, BigDecimal.valueOf(subtotal))
                        .longValueExact();
        long total = subtotal - discount;
        if (request.expectedTotal() != total) {
            throw new PriceChangedException(total);
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        OrderRepository.Order order = new OrderRepository.Order(id, Documents.number("KSQ"), ownerId, request.locationId(),
                request.fulfillment(), address(request), OrderStatus.PENDING_PAYMENT, subtotal, discount, total, 0, 0,
                null, hash, now.plus(paymentWindow), now);
        repository.insert(order, key);
        repository.addHistory(id, null, OrderStatus.PENDING_PAYMENT, ownerId, null);

        long[] discounts = OrderMath.splitDiscount(amounts, discount);
        List<StockPort.Need> needs = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        for (int i = 0; i < request.items().size(); i++) {
            OrderRequest.Item line = request.items().get(i);
            ProductResponse product = products.get(line.sku());
            OrderRepository.Item item = new OrderRepository.Item(UUID.randomUUID(), id, product.sku(), product.name(),
                    price(product), line.quantity(), discounts[i], 0);
            repository.insertItem(item, i + 1);
            if (product.components().isEmpty()) {
                needs.add(new StockPort.Need(item.id(), product.sku(), line.quantity()));
                names.put(product.sku(), product.name());
            } else {
                for (ProductResponse.Component part : product.components()) {
                    needs.add(new StockPort.Need(item.id(), part.sku(), part.quantity() * line.quantity()));
                    names.put(part.sku(), part.name());
                }
            }
        }
        // Terakhir, supaya barang yang laris tidak terkunci lebih lama dari perlunya.
        try {
            stock.reserve(id, request.locationId(), needs);
        } catch (InsufficientStockException ex) {
            throw new InsufficientStockException(names.get(ex.getSku()), ex.getAvailable());
        }
        return views.one(order);
    }

    private Map<String, ProductResponse> products(List<OrderRequest.Item> items) {
        Set<String> skus = new HashSet<>();
        for (OrderRequest.Item item : items) {
            if (!skus.add(item.sku())) {
                throw new IllegalArgumentException("Satu barang hanya boleh satu baris: " + item.sku());
            }
        }
        Map<String, ProductResponse> products = catalog.forSale(skus);
        for (String sku : skus) {
            if (!products.containsKey(sku)) {
                throw new ResourceConflictException("Barang ini sudah tidak dijual: " + sku);
            }
        }
        return products;
    }

    @Transactional
    @Timed(value = "order.pay", description = "Latency membayar pesanan")
    public OrderResponse pay(UUID id, String ownerId, PayRequest request) {
        OrderRepository.Order order = lockOwned(id, ownerId);
        if (order.paymentId() != null) {
            if (order.paidIdr() == request.idr() && order.paidPoints() == request.points()) {
                return views.one(order);
            }
            throw new ResourceConflictException("Pesanan ini sudah dibayar");
        }
        if (order.status() == OrderStatus.CANCELLED) {
            throw new ResourceConflictException("Pesanan ini sudah dibatalkan");
        }
        // Job kedaluwarsa bisa terlambat; batas waktunya tidak.
        if (order.status() == OrderStatus.EXPIRED || !order.expiresAt().isAfter(Instant.now())) {
            throw new OrderExpiredException();
        }
        if (Math.addExact(request.idr(), request.points()) != order.total()) {
            throw new IllegalArgumentException("Jumlah pembayaran harus sama dengan total pesanan, "
                    + Rupiah.format(order.total()));
        }
        stock.commit(id);
        LocationResponse store = locations.get(order.locationId(), true);
        UUID paymentId = ledger.payOrder(new OrderLedger.Payment(id, order.number(), ownerId, store.merchantId(),
                BigDecimal.valueOf(request.idr()), BigDecimal.valueOf(request.points()),
                BigDecimal.valueOf(order.discount())));
        repository.markPaid(id, paymentId, request.idr(), request.points());
        repository.addHistory(id, order.status(), OrderStatus.PAID, ownerId, null);
        OrderRepository.Order paid = repository.find(id).orElseThrow();
        publish(OrderEvent.PAID, paid, null);
        return views.one(paid);
    }

    @Transactional
    public OrderResponse cancel(UUID id, String ownerId) {
        OrderRepository.Order order = lockOwned(id, ownerId);
        if (order.status() == OrderStatus.CANCELLED) {
            return views.one(order);
        }
        if (order.status() != OrderStatus.PENDING_PAYMENT) {
            throw new ResourceConflictException(order.status() == OrderStatus.EXPIRED
                    ? "Pesanan ini sudah lewat batas waktu bayar"
                    : "Pesanan ini sudah dibayar. Ajukan pengembalian");
        }
        close(order, OrderStatus.CANCELLED, ownerId);
        return views.one(repository.find(id).orElseThrow());
    }

    /** @return true bila pesanan ini baru saja dikedaluwarsakan */
    @Transactional
    public boolean expire(UUID id) {
        Optional<OrderRepository.Order> due = repository.lockIfDue(id);
        due.ifPresent(order -> close(order, OrderStatus.EXPIRED, SYSTEM));
        return due.isPresent();
    }

    private void close(OrderRepository.Order order, OrderStatus status, String actor) {
        coupons.release(order.id());
        stock.release(order.id());
        repository.setStatus(order.id(), status);
        repository.addHistory(order.id(), order.status(), status, actor, null);
    }

    @Transactional
    public OrderResponse advance(UUID id, OrderStatus status, String actor) {
        OrderRepository.Order order = repository.lock(id).orElseThrow(() -> notFound(id));
        if (order.status() == status) {
            return views.one(order);
        }
        if (status != order.status().nextInStore(order.fulfillment())) {
            throw new ResourceConflictException("Status pesanan sudah berubah. Muat ulang lalu coba lagi");
        }
        if (status.handsOver(order.fulfillment())) {
            stock.fulfil(id, actor);
        }
        repository.setStatus(id, status);
        repository.addHistory(id, order.status(), status, actor, null);
        OrderRepository.Order moved = repository.find(id).orElseThrow();
        if (status == OrderStatus.COMPLETED) {
            publish(OrderEvent.COMPLETED, moved, null);
        }
        return views.one(moved);
    }

    void publish(String type, OrderRepository.Order order, UUID refundId) {
        outbox.enqueue(OrderEvent.TOPIC, "ORDER", order.id().toString(), type, new OrderEvent(order.id(),
                order.number(), order.ownerId(), order.locationId(), order.status(), order.total(), refundId,
                Instant.now()));
    }

    /** @param ownerId {@code null} untuk admin */
    @Transactional(readOnly = true)
    public OrderResponse get(UUID id, String ownerId) {
        return views.one(owned(repository.find(id), id, ownerId));
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> mine(String ownerId, Collection<OrderStatus> statuses, int page, int size) {
        return views.page(new OrderRepository.Filter(ownerId, null, statuses, false, page(page), size(size)));
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> inStore(UUID locationId, Collection<OrderStatus> statuses, int page, int size) {
        List<OrderStatus> wanted = (statuses.isEmpty() ? IN_STORE : statuses).stream()
                .filter(IN_STORE::contains).toList();
        if (wanted.isEmpty()) {
            throw new IllegalArgumentException("Toko hanya melihat pesanan yang sudah dibayar");
        }
        // Yang masih dikerjakan tampil dari yang paling lama menunggu.
        boolean queue = wanted.stream().noneMatch(FINISHED::contains);
        return views.page(new OrderRepository.Filter(null, locationId, wanted, queue, page(page), size(size)));
    }

    /** Lokasi pesanan yang terlihat toko, untuk memeriksa hak petugas sebelum mengubahnya. */
    @Transactional(readOnly = true)
    public UUID storeOf(UUID id) {
        return repository.find(id).filter(order -> IN_STORE.contains(order.status()))
                .orElseThrow(() -> notFound(id)).locationId();
    }

    private OrderRepository.Order lockOwned(UUID id, String ownerId) {
        return owned(repository.lock(id), id, ownerId);
    }

    /** Pesanan orang lain dijawab sama dengan pesanan yang tidak ada. */
    static OrderRepository.Order owned(Optional<OrderRepository.Order> order, UUID id, String ownerId) {
        return order.filter(found -> ownerId == null || found.ownerId().equals(ownerId))
                .orElseThrow(() -> notFound(id));
    }

    static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("Pesanan tidak ditemukan: " + id);
    }

    static int page(int page) {
        return Math.max(page, 0);
    }

    static int size(int size) {
        return Math.min(Math.max(size, 1), 100);
    }

    private static long price(ProductResponse product) {
        return product.price().longValueExact();
    }

    private static String address(OrderRequest request) {
        if (!OrderStatus.DELIVERY.equals(request.fulfillment())) {
            return null;
        }
        if (request.deliveryAddress() == null || request.deliveryAddress().isBlank()) {
            throw new IllegalArgumentException("Alamat wajib diisi untuk pengantaran");
        }
        return request.deliveryAddress().trim();
    }
}
