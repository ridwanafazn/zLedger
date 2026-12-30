package com.kiosq.zledger.service;

import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.VoucherStatus;
import com.kiosq.zledger.dto.VoucherCreateRequest;
import com.kiosq.zledger.dto.VoucherRaceResponse;
import com.kiosq.zledger.dto.VoucherRaceResponse.Attempt;
import com.kiosq.zledger.dto.VoucherResponse;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.repository.AccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bukti konkurensi: 20 dompet menukar voucher berkuota 5 pada saat yang sama lewat
 * {@link VoucherService#redeem} yang sama dengan yang dipakai pelanggan.
 * <p>
 * Dijalankan di server supaya admin demo tidak perlu hak membuat voucher atau memakai dompet lain.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class VoucherRaceService {

    static final int OWNERS = 20;
    static final int QUOTA = 5;

    private final VoucherService voucherService;
    private final AccountRepository accountRepository;
    /** Satu lomba memakai 20 koneksi database, jadi tidak boleh bertumpuk. */
    private final AtomicBoolean running = new AtomicBoolean();

    public VoucherRaceResponse run() {
        if (!running.compareAndSet(false, true)) {
            throw new ResourceConflictException("Uji konkurensi sedang berjalan, coba lagi sebentar");
        }
        try {
            List<String> owners = openWallets();
            UUID voucherId = createVoucher();
            List<Attempt> results = race(voucherId, owners);
            return new VoucherRaceResponse(voucherService.get(voucherId), results);
        } finally {
            running.set(false);
        }
    }

    private List<String> openWallets() {
        List<String> owners = new ArrayList<>();
        for (int i = 1; i <= OWNERS; i++) {
            String owner = "proof-user-%02d".formatted(i);
            owners.add(owner);
            if (!accountRepository.existsAccountByOwnerIdAndCurrencyCustom(owner, Currency.A_POIN)) {
                accountRepository.save(Account.builder()
                        .ownerId(owner).accountName("Proof User " + i)
                        .accountType(AccountType.LIABILITY).currency(Currency.A_POIN)
                        .balance(new BigDecimal("1000")).openingBalance(new BigDecimal("1000"))
                        .build());
            }
        }
        return owners;
    }

    private UUID createVoucher() {
        LocalDateTime now = LocalDateTime.now();
        VoucherResponse voucher = voucherService.create(VoucherCreateRequest.builder()
                .code("PROOF-" + System.currentTimeMillis())
                .name("Proof Concurrency")
                .description("Voucher untuk membuktikan kuota tidak oversell")
                .pointsCost(BigDecimal.ONE).totalQuota(QUOTA)
                .startsAt(now.minusHours(1)).endsAt(now.plusHours(1))
                .build());
        voucherService.updateStatus(voucher.getId(), VoucherStatus.ACTIVE);
        return voucher.getId();
    }

    private List<Attempt> race(UUID voucherId, List<String> owners) {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(OWNERS)) {
            List<Future<Attempt>> futures = owners.stream()
                    .map(owner -> pool.submit(() -> {
                        start.await();
                        return redeem(voucherId, owner);
                    })).toList();
            start.countDown();
            List<Attempt> results = new ArrayList<>();
            for (Future<Attempt> future : futures) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Uji konkurensi terputus", ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException("Uji konkurensi gagal", ex);
        }
    }

    private Attempt redeem(UUID voucherId, String owner) {
        long started = System.nanoTime();
        try {
            int remaining = voucherService.redeem(voucherId, owner).getRemainingQuota();
            return new Attempt(owner, true, 200, millisSince(started), remaining, null);
        } catch (IllegalArgumentException | ResponseStatusException ex) {
            // Kuota habis: penolakan yang memang diharapkan.
            int status = ex instanceof ResponseStatusException http ? http.getStatusCode().value() : 400;
            return new Attempt(owner, false, status, millisSince(started), null, "INVALID_REQUEST");
        } catch (RuntimeException ex) {
            log.error("Penukaran dalam uji konkurensi gagal", ex);
            return new Attempt(owner, false, 500, millisSince(started), null, "INTERNAL_SERVER_ERROR");
        }
    }

    private static double millisSince(long started) {
        return (System.nanoTime() - started) / 1_000_000.0;
    }
}
