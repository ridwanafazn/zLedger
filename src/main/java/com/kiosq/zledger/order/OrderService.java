package com.kiosq.zledger.order;

import com.kiosq.zledger.catalog.CatalogPort;
import com.kiosq.zledger.catalog.ProductResponse;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.infrastructure.Documents;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.Rupiah;
import com.kiosq.zledger.infrastructure.ServiceUnavailableException;
import com.kiosq.zledger.inventory.InsufficientStockException;
import com.kiosq.zledger.inventory.OrderStock;
import com.kiosq.zledger.service.CouponPort;
import com.kiosq.zledger.service.LocationPort;
import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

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
 * Pesanan, stok, dan uang punya transaksi masing-masing; {@link OrderSagas} yang menyatukan hasilnya (ADR-014).
 */
@Service
@RequiredArgsConstructor
class OrderService {

    /** Mencegah satu akun menahan stok banyak toko tanpa membayar. */
    static final int MAX_PENDING = 5;
    static final String SYSTEM = "sistem";
    private static final int CREATE_WAIT_ROUNDS = 50;

    /** Yang terlihat toko: pesanan yang belum dibayar bukan urusannya. */
    private static final Set<OrderStatus> IN_STORE = Set.of(OrderStatus.PAID, OrderStatus.PREPARING,
            OrderStatus.READY, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.COMPLETED, OrderStatus.REFUNDED);
    private static final Set<OrderStatus> FINISHED = Set.of(OrderStatus.COMPLETED, OrderStatus.REFUNDED);

    private final OrderRepository repository;
    private final OrderViews views;
    private final CatalogPort catalog;
    private final OrderStock stock;
    private final CouponPort coupons;
    private final LocationPort locations;
    private final OrderSagas sagas;
    private final TransactionTemplate transaction;
    @Value("${app.order.payment-window:15m}")
    private Duration paymentWindow;

    @Timed(value = "order.create", description = "Latency membuat pesanan")
    public OrderResponse create(String ownerId, String key, OrderRequest request) {
        String hash = Documents.fingerprint(request);
        Optional<OrderResponse> earlier = replay(ownerId, key, hash);
        if (earlier.isPresent()) {
            return earlier.get();
        }
        LocationResponse store = locations.get(request.locationId(), false);
        if (!"STORE".equals(store.type())) {
            throw new IllegalArgumentException(store.name() + " bukan toko");
        }
        Map<String, ProductResponse> products = products(request.items());
        List<Long> amounts = request.items().stream()
                .map(item -> price(products.get(item.sku())) * item.quantity()).toList();
        long subtotal = amounts.stream().mapToLong(Long::longValue).sum();
        if (request.voucherRedemptionId() == null) {
            requireExpected(request, subtotal);
        }

        UUID id = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        OrderRepository.Order order = new OrderRepository.Order(id, Documents.number("KSQ"), ownerId, request.locationId(),
                request.fulfillment(), address(request), OrderStatus.PENDING_PAYMENT, subtotal, 0, subtotal, 0, 0,
                null, hash, now.plus(paymentWindow), now);
        List<OrderRepository.Item> items = new ArrayList<>();
        List<OrderStock.Need> needs = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        for (OrderRequest.Item line : request.items()) {
            ProductResponse product = products.get(line.sku());
            OrderRepository.Item item = new OrderRepository.Item(UUID.randomUUID(), id, product.sku(), product.name(),
                    price(product), line.quantity(), 0, 0);
            items.add(item);
            if (product.components().isEmpty()) {
                needs.add(new OrderStock.Need(item.id(), product.sku(), line.quantity()));
                names.put(product.sku(), product.name());
            } else {
                for (ProductResponse.Component part : product.components()) {
                    needs.add(new OrderStock.Need(item.id(), part.sku(), part.quantity() * line.quantity()));
                    names.put(part.sku(), part.name());
                }
            }
        }
        Optional<InsufficientStockException> shortage = shortage(request.locationId(), needs, names);
        if (shortage.isPresent()) {
            // Kembaran permintaan ini bisa baru saja mengambil barang terakhir.
            return replay(ownerId, key, hash).orElseThrow(shortage::get);
        }

        Saga saga = transaction.execute(status -> {
            repository.lockOwner(ownerId);
            if (repository.findByKey(ownerId, key).isPresent()) {
                return null;
            }
            if (repository.countPending(ownerId) >= MAX_PENDING) {
                throw new ResourceConflictException("Masih ada " + MAX_PENDING
                        + " pesanan yang belum dibayar. Bayar atau batalkan dulu");
            }
            repository.insert(order, key);
            repository.addHistory(id, null, OrderStatus.PENDING_PAYMENT, ownerId, null);
            for (int i = 0; i < items.size(); i++) {
                repository.insertItem(items.get(i), i + 1);
            }
            return sagas.begin(id, Saga.Kind.CREATE, new Saga.Create(request.voucherRedemptionId() != null));
        });
        if (saga == null) {
            return create(ownerId, key, request);
        }
        boolean done = sagas.create(saga, () -> {
            long discount = request.voucherRedemptionId() == null ? 0 : coupons.claim(request.voucherRedemptionId(),
                    ownerId, id, BigDecimal.valueOf(subtotal)).longValueExact();
            requireExpected(request, subtotal - discount);
            return discount;
        }, () -> {
            // Terakhir, supaya barang yang laris tidak tertahan lebih lama dari perlunya.
            try {
                stock.reserve(id, request.locationId(), needs);
            } catch (InsufficientStockException ex) {
                throw named(ex, names);
            }
        }, discount -> () -> {
            if (discount > 0) {
                long[] parts = OrderMath.splitDiscount(amounts, discount);
                repository.setDiscount(id, discount);
                for (int i = 0; i < parts.length; i++) {
                    repository.setItemDiscount(items.get(i).id(), parts[i]);
                }
            }
        });
        if (!done) {
            throw new ServiceUnavailableException("Pesanan belum bisa dibuat. Coba lagi sebentar lagi", true, null);
        }
        return views.one(repository.find(id).orElseThrow());
    }

    /** Pesanan yang sudah dibuat dengan kunci ini. Yang sedang dibuat permintaan lain ditunggu. */
    private Optional<OrderResponse> replay(String ownerId, String key, String hash) {
        for (int round = 0; round < CREATE_WAIT_ROUNDS; round++) {
            Optional<OrderRepository.Order> earlier = repository.findByKey(ownerId, key);
            if (earlier.isEmpty()) {
                return Optional.empty();
            }
            if (!earlier.get().requestHash().equals(hash)) {
                throw new IdempotencyRejectedException("Kunci idempotency ini sudah dipakai untuk pesanan lain");
            }
            UUID id = earlier.get().id();
            if (sagas.running(List.of(id)).get(id) != Saga.Kind.CREATE) {
                // Dibaca ulang: potongan vouchernya baru tersimpan saat pesanannya jadi.
                return repository.find(id).map(views::one);
            }
            OrderSagas.pause();
        }
        throw new OrderSagas.BusyException();
    }

    private static void requireExpected(OrderRequest request, long total) {
        if (request.expectedTotal() != total) {
            throw new PriceChangedException(total);
        }
    }

    /** Pembaca saja: rebutan barang yang habis dijawab tanpa menulis apa pun. Penentunya tetap {@code reserve}. */
    private Optional<InsufficientStockException> shortage(UUID locationId, List<OrderStock.Need> needs,
                                                          Map<String, String> names) {
        Map<String, Integer> available = stock.available(locationId, names.keySet());
        Map<String, Integer> wanted = new HashMap<>();
        needs.forEach(need -> wanted.merge(need.sku(), need.quantity(), Math::addExact));
        return wanted.entrySet().stream().filter(need -> need.getValue() > available.getOrDefault(need.getKey(), 0))
                .findFirst().map(need -> new InsufficientStockException(names.get(need.getKey()),
                        available.getOrDefault(need.getKey(), 0)));
    }

    private static InsufficientStockException named(InsufficientStockException ex, Map<String, String> names) {
        return new InsufficientStockException(names.getOrDefault(ex.getSku(), ex.getSku()), ex.getAvailable());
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

    /** Bila hasilnya belum pasti, jawabannya {@code processing} dan pembayarannya diteruskan di latar belakang. */
    @Timed(value = "order.pay", description = "Latency membayar pesanan")
    public OrderResponse pay(UUID id, String ownerId, PayRequest request) {
        OrderRepository.Order found = owned(repository.find(id), id, ownerId);
        String storeOwner = locations.get(found.locationId(), true).merchantId();
        try {
            sagas.execute(id, order -> startPaying(order, request, storeOwner));
        } catch (OrderSagas.BusyException ex) {
            // Permintaan kembar yang masih berjalan menentukan hasilnya.
        }
        return views.one(repository.find(id).orElseThrow());
    }

    private Saga startPaying(OrderRepository.Order order, PayRequest request, String storeOwner) {
        if (order.paymentId() != null) {
            if (order.paidIdr() == request.idr() && order.paidPoints() == request.points()) {
                return null;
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
        return sagas.begin(order.id(), Saga.Kind.PAY,
                new Saga.Pay(order.ownerId(), storeOwner, request.idr(), request.points()));
    }

    public OrderResponse cancel(UUID id, String ownerId) {
        owned(repository.find(id), id, ownerId);
        sagas.execute(id, order -> {
            if (order.status() == OrderStatus.CANCELLED) {
                return null;
            }
            if (order.status() != OrderStatus.PENDING_PAYMENT) {
                throw new ResourceConflictException(order.status() == OrderStatus.EXPIRED
                        ? "Pesanan ini sudah lewat batas waktu bayar"
                        : "Pesanan ini sudah dibayar. Ajukan pengembalian");
            }
            return close(order, OrderStatus.CANCELLED, ownerId);
        });
        return views.one(repository.find(id).orElseThrow());
    }

    /** @return true bila pesanan ini baru saja dikedaluwarsakan */
    public boolean expire(UUID id) {
        Saga saga = transaction.execute(status -> repository.lockIfDue(id)
                .filter(order -> sagas.running(List.of(id)).isEmpty())
                .map(order -> close(order, OrderStatus.EXPIRED, SYSTEM)).orElse(null));
        if (saga != null) {
            sagas.run(saga);
        }
        return saga != null;
    }

    /** Batalnya langsung berlaku; stok dan vouchernya pasti menyusul walau service-nya sedang mati. */
    private Saga close(OrderRepository.Order order, OrderStatus status, String actor) {
        repository.setStatus(order.id(), status);
        repository.addHistory(order.id(), order.status(), status, actor, null);
        return sagas.begin(order.id(), Saga.Kind.RELEASE, new Saga.Release(order.discount() > 0));
    }

    public OrderResponse advance(UUID id, OrderStatus status, String actor) {
        sagas.execute(id, order -> {
            if (order.status() == status) {
                return null;
            }
            if (status != order.status().nextInStore(order.fulfillment())) {
                throw new ResourceConflictException("Status pesanan sudah berubah. Muat ulang lalu coba lagi");
            }
            if (status.handsOver(order.fulfillment())) {
                return sagas.begin(id, Saga.Kind.FULFIL, new Saga.Fulfil(status, actor));
            }
            sagas.moved(id, order.status(), status, actor);
            return null;
        });
        return views.one(repository.find(id).orElseThrow());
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
