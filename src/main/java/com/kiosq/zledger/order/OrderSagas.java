package com.kiosq.zledger.order;

import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.ServiceUnavailableException;
import com.kiosq.zledger.infrastructure.metrics.FinLedgerMetrics;
import com.kiosq.zledger.infrastructure.outbox.OutboxService;
import com.kiosq.zledger.inventory.OrderStock;
import com.kiosq.zledger.service.CouponPort;
import com.kiosq.zledger.service.OrderLedger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Menjalankan pekerjaan yang melewati pesanan, stok, dan ledger tanpa transaksi bersama (ADR-014).
 * <p>
 * Setiap langkah aman diulang dan punya tiga kemungkinan hasil: berhasil, ditolak, atau tidak diketahui. Yang ditolak
 * dibatalkan saat itu juga. Yang tidak diketahui tidak pernah ditebak: pekerjaannya tetap RUNNING dan
 * {@link #resumeDue} mengulanginya sampai jawabannya jelas.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class OrderSagas {

    private static final int PER_ROUND = 50;
    private static final int WAIT_ROUNDS = 50;
    private static final long WAIT_MS = 100;

    private final SagaRepository repository;
    private final OrderRepository orders;
    private final OrderStock stock;
    private final CouponPort coupons;
    private final OrderLedger ledger;
    private final OutboxService outbox;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final FinLedgerMetrics metrics;

    /** Pesanannya masih dikerjakan permintaan lain setelah beberapa detik ditunggu. */
    static class BusyException extends ResourceConflictException {
        BusyException() {
            super("Pesanan ini masih diproses. Tunggu sebentar lalu muat ulang");
        }
    }

    /** Langkah yang pasti tidak terjadi, jadi sisanya boleh dibatalkan. */
    private static final class Refused extends RuntimeException {
        private final RuntimeException reason;

        private Refused(RuntimeException reason) {
            super(reason);
            this.reason = reason;
        }
    }

    /**
     * Mengunci pesanan yang sedang tidak dikerjakan, lalu mengerjakan yang diputuskan {@code decide}.
     *
     * @param decide dipanggil dalam transaksi; mengembalikan saga baru, atau {@code null} bila tidak ada yang tersisa
     * @return false bila hasilnya belum diketahui dan pekerjaannya diteruskan di latar belakang
     */
    boolean execute(UUID orderId, Function<OrderRepository.Order, Saga> decide) {
        record Turn(boolean busy, Saga saga) {
        }
        for (int round = 0; round < WAIT_ROUNDS; round++) {
            Turn turn = transaction.execute(status -> {
                OrderRepository.Order order = orders.lock(orderId).orElseThrow(() -> OrderService.notFound(orderId));
                return repository.running(List.of(orderId)).isEmpty()
                        ? new Turn(false, decide.apply(order)) : new Turn(true, null);
            });
            if (!turn.busy()) {
                return turn.saga() == null || run(turn.saga());
            }
            pause();
        }
        throw new BusyException();
    }

    static void pause() {
        try {
            Thread.sleep(WAIT_MS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusyException();
        }
    }

    /** Dipanggil di dalam transaksi yang mengunci pesanannya. */
    Saga begin(UUID orderId, Saga.Kind kind, Record payload) {
        Saga saga = new Saga(UUID.randomUUID(), orderId, kind, json.writeValueAsString(payload), 0);
        repository.insert(saga);
        return saga;
    }

    Map<UUID, Saga.Kind> running(Collection<UUID> orderIds) {
        return repository.running(orderIds);
    }

    /**
     * @return false bila hasilnya belum diketahui
     * @throws RuntimeException alasan penolakan, setelah semua langkah sebelumnya dibatalkan
     */
    boolean run(Saga saga) {
        return run(saga, () -> forward(saga));
    }

    boolean run(Saga saga, Runnable forward) {
        try {
            forward.run();
            return true;
        } catch (Refused refused) {
            try {
                compensate(saga);
            } catch (RuntimeException ex) {
                postpone(saga, ex);
                return false;
            }
            throw refused.reason;
        } catch (RuntimeException ex) {
            postpone(saga, ex);
            return false;
        }
    }

    private void forward(Saga saga) {
        switch (saga.kind()) {
            case CREATE -> compensate(saga);
            case PAY -> pay(saga, read(saga, Saga.Pay.class));
            case RELEASE -> release(saga, read(saga, Saga.Release.class));
            case FULFIL -> fulfil(saga, read(saga, Saga.Fulfil.class));
            case REFUND -> refund(saga, read(saga, Saga.Refund.class));
        }
    }

    /** Dijalankan permintaan yang memesan. Bila terputus di tengah, pembelinya tidak pernah menerima pesanannya. */
    boolean create(Saga saga, Supplier<Long> claimCoupon, Runnable reserve, Function<Long, Runnable> save) {
        return run(saga, () -> {
            long discount = step(saga, claimCoupon);
            step(saga, reserve);
            finish(saga, Saga.Outcome.COMPLETED, save.apply(discount));
        });
    }

    private void pay(Saga saga, Saga.Pay pay) {
        UUID id = saga.orderId();
        OrderRepository.Order order = orders.find(id).orElseThrow();
        step(saga, () -> stock.commit(id));
        UUID journal = step(saga, () -> ledger.payOrder(new OrderLedger.Payment(id, order.number(), pay.ownerId(),
                pay.storeOwner(), BigDecimal.valueOf(pay.idr()), BigDecimal.valueOf(pay.points()),
                BigDecimal.valueOf(order.discount()))));
        finish(saga, Saga.Outcome.COMPLETED, () -> {
            orders.markPaid(id, journal, pay.idr(), pay.points());
            orders.addHistory(id, order.status(), OrderStatus.PAID, pay.ownerId(), null);
            publish(OrderEvent.PAID, id, null);
        });
    }

    private void release(Saga saga, Saga.Release release) {
        if (release.voucher()) {
            coupons.release(saga.orderId());
        }
        stock.release(saga.orderId());
        finish(saga, Saga.Outcome.COMPLETED, () -> { });
    }

    private void fulfil(Saga saga, Saga.Fulfil fulfil) {
        UUID id = saga.orderId();
        OrderStatus before = orders.find(id).orElseThrow().status();
        step(saga, () -> stock.fulfil(id, fulfil.actor()));
        finish(saga, Saga.Outcome.COMPLETED, () -> moved(id, before, fulfil.status(), fulfil.actor()));
    }

    /** Di dalam transaksi. */
    void moved(UUID id, OrderStatus from, OrderStatus to, String actor) {
        orders.setStatus(id, to);
        orders.addHistory(id, from, to, actor, null);
        if (to == OrderStatus.COMPLETED) {
            publish(OrderEvent.COMPLETED, id, null);
        }
    }

    /** Uang lebih dulu, karena hanya ledger yang bisa menolak. Sesudah itu stoknya pasti menyusul. */
    private void refund(Saga saga, Saga.Refund decision) {
        UUID id = saga.orderId();
        UUID refundId = decision.refundId();
        OrderRepository.Order order = orders.find(id).orElseThrow();
        OrderRepository.Refund refund = orders.findRefund(refundId).orElseThrow();
        List<OrderRepository.RefundItem> lines = orders.refundItems(List.of(refundId)).get(refundId);
        Map<UUID, OrderRepository.Item> items = orders.items(List.of(id)).get(id).stream()
                .collect(Collectors.toMap(OrderRepository.Item::id, Function.identity()));

        OrderLedger.Refunded posted = step(saga, () -> ledger.refundOrder(new OrderLedger.Refund(refundId,
                order.number(), order.paymentId(), order.ownerId(), decision.storeOwner(),
                BigDecimal.valueOf(refund.idr()), BigDecimal.valueOf(refund.points()),
                BigDecimal.valueOf(refund.subsidy()))));
        boolean handedOver = order.status() == OrderStatus.COMPLETED;
        List<OrderRepository.RefundItem> returned = !handedOver ? lines : lines.stream()
                .filter(line -> decision.restock().contains(items.get(line.itemId()).sku())).toList();
        List<OrderStock.Portion> portions = returned.stream().map(line -> new OrderStock.Portion(line.itemId(),
                line.quantity(), items.get(line.itemId()).quantity())).toList();
        if (!handedOver) {
            stock.releasePortions(id, refundId.toString(), portions);
        } else if (!portions.isEmpty()) {
            stock.takeBack(id, refundId.toString(), portions, decision.actor());
        }

        finish(saga, Saga.Outcome.COMPLETED, () -> {
            lines.forEach(line -> orders.addRefunded(line.itemId(), line.quantity()));
            if (handedOver) {
                returned.forEach(line -> orders.setRestock(refundId, line.itemId()));
            }
            orders.decide(refundId, RefundResponse.COMPLETED, decision.actor(), decision.note(),
                    posted.transactionId(), posted.pointsRevoked().longValueExact());
            if (orders.items(List.of(id)).get(id).stream().allMatch(item -> item.refunded() == item.quantity())) {
                orders.setStatus(id, OrderStatus.REFUNDED);
                orders.addHistory(id, order.status(), OrderStatus.REFUNDED, decision.actor(), null);
            }
            publish(OrderEvent.REFUNDED, id, refundId);
        });
    }

    private void compensate(Saga saga) {
        UUID id = saga.orderId();
        switch (saga.kind()) {
            case CREATE -> {
                if (read(saga, Saga.Create.class).voucher()) {
                    coupons.release(id);
                }
                stock.release(id);
                finish(saga, Saga.Outcome.COMPENSATED, () -> orders.delete(id));
            }
            case PAY -> {
                try {
                    stock.uncommit(id);
                } catch (RuntimeException ex) {
                    // Hanya penanda: stoknya tetap ditahan, dan pembatalan atau pembayaran berikutnya tetap jalan.
                    log.warn("Penanda bayar pesanan {} gagal dicabut: {}", id, ex.getMessage());
                }
                finish(saga, Saga.Outcome.COMPENSATED, () -> { });
            }
            // Yang ditolak adalah langkah pertamanya, jadi belum ada yang perlu dikembalikan.
            default -> finish(saga, Saga.Outcome.COMPENSATED, () -> { });
        }
    }

    private void finish(Saga saga, Saga.Outcome outcome, Runnable changes) {
        transaction.executeWithoutResult(status -> {
            if (!repository.finish(saga.id(), outcome)) {
                throw new IllegalStateException("Saga " + saga.id() + " sudah diselesaikan pihak lain");
            }
            changes.run();
        });
        metrics.sagaFinished(saga.kind().name(), outcome.name());
    }

    private void step(Saga saga, Runnable work) {
        step(saga, () -> {
            work.run();
            return null;
        });
    }

    private static <T> T step(Saga saga, Supplier<T> work) {
        try {
            return work.get();
        } catch (RuntimeException ex) {
            throw refused(ex, saga) ? new Refused(ex) : ex;
        }
    }

    /**
     * Penolakan service adalah jawaban pasti, karena catatan "sudah pernah" selalu diperiksa lebih dulu. Service yang
     * tidak terhubung hanya pasti bila belum pernah dicoba.
     */
    private static boolean refused(RuntimeException ex, Saga saga) {
        if (ex instanceof ServiceUnavailableException unavailable) {
            return !unavailable.isMaybeDone() && saga.attempts() == 0;
        }
        if (ex instanceof PessimisticLockingFailureException || ex instanceof DataIntegrityViolationException) {
            return true;
        }
        return !(ex instanceof DataAccessException) && !(ex instanceof TransactionException)
                && !(ex instanceof RestClientException);
    }

    private void postpone(Saga saga, RuntimeException ex) {
        metrics.sagaPostponed(saga.kind().name());
        log.warn("Saga {} pesanan {} belum selesai (percobaan {}): {}", saga.kind(), saga.orderId(),
                saga.attempts() + 1, ex.toString());
        try {
            repository.failed(saga.id(), ex.toString());
        } catch (RuntimeException unavailable) {
            log.warn("Alasannya gagal dicatat: {}", unavailable.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${app.order.saga-interval-ms:5000}")
    int resumeDue() {
        List<Saga> due = transaction.execute(status -> repository.claimDue(PER_ROUND));
        int finished = 0;
        for (Saga saga : due) {
            try {
                finished += run(saga) ? 1 : 0;
            } catch (RuntimeException ex) {
                finished++;
                log.info("Saga {} pesanan {} dibatalkan: {}", saga.kind(), saga.orderId(), ex.getMessage());
            }
        }
        return finished;
    }

    private void publish(String type, UUID orderId, UUID refundId) {
        OrderRepository.Order order = orders.find(orderId).orElseThrow();
        outbox.enqueue(OrderEvent.TOPIC, "ORDER", orderId.toString(), type, new OrderEvent(orderId, order.number(),
                order.ownerId(), order.locationId(), order.status(), order.total(), refundId, Instant.now()));
    }

    private <T> T read(Saga saga, Class<T> type) {
        return json.readValue(saga.payload(), type);
    }
}
