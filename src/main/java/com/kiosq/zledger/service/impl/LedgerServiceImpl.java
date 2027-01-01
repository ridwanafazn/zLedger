package com.kiosq.zledger.service.impl;

import com.kiosq.zledger.repository.LocationRepository;
import com.kiosq.zledger.domain.entities.Location;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.AccountStatus;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.EntryType;
import com.kiosq.zledger.domain.enums.ReferenceType;
import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.entities.JournalTransaction;
import com.kiosq.zledger.domain.entities.LedgerEntry;
import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.dto.CheckoutRequest;
import com.kiosq.zledger.dto.CheckoutResponse;
import com.kiosq.zledger.dto.MutationResponse;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.ReversalResponse;
import com.kiosq.zledger.dto.TransactionDetailResponse;
import com.kiosq.zledger.dto.TransactionSummaryResponse;
import com.kiosq.zledger.infrastructure.AccountInactiveException;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.Idempotent;
import com.kiosq.zledger.infrastructure.InsufficientBalanceException;
import com.kiosq.zledger.infrastructure.ReservedIdempotencyKeys;
import com.kiosq.zledger.infrastructure.outbox.OutboxService;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.repository.JournalTransactionRepository;
import com.kiosq.zledger.repository.LedgerEntryRepository;
import com.kiosq.zledger.service.LedgerService;
import com.kiosq.zledger.service.OrderLedger;
import com.kiosq.zledger.repository.VoucherRedemptionRepository;
import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Implementasi {@link LedgerService} dengan double-entry ledger yang immutable.
 * <p>
 * Alur {@link #processMultiTenderPayment}:
 * <ol>
 *   <li>Kunci akaun pelanggan dan merchant secara pessimistik</li>
 *   <li>Validasi balans pelanggan mencukupi untuk setiap tender</li>
 *   <li>Buat {@link JournalTransaction}</li>
 *   <li>Buat {@link LedgerEntry} debit (pelanggan) dan credit (merchant) — jumlah DEBIT = CREDIT</li>
 *   <li>Kemaskini balans akaun</li>
 *   <li>Daftarkan event poin ke outbox; poin dikreditkan oleh {@link #awardPoints}</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LedgerServiceImpl implements LedgerService, OrderLedger {

    /** Setiap Rp1.000 yang dibayar dengan IDR menghasilkan 1 A_Poin (dibulatkan ke bawah). */
    private static final BigDecimal IDR_PER_POINT = new BigDecimal("1000");
    private static final String REWARD_KEY_PREFIX = "REWARD-";
    private static final String ORDER_PAYMENT_KEY_PREFIX = "ORDER-PAY-";
    private static final String ORDER_REFUND_KEY_PREFIX = "ORDER-REFUND-";
    private static final String ORDER_REVOKE_KEY_PREFIX = "ORDER-REVOKE-";
    /** Satu akun potongan voucher per toko; satu akun bersama akan dikunci setiap pesanan bervoucher. */
    private static final String SUBSIDY_OWNER_PREFIX = "system-promo-";

    private final AccountRepository accountRepository;
    private final JournalTransactionRepository journalTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final OutboxService outboxService;
    private final LocationRepository locationRepository;
    private final VoucherRedemptionRepository voucherRedemptionRepository;

    @Override
    @Transactional
    @Idempotent
    @Timed(value = "ledger.checkout", description = "Latency proses checkout multi-tender")
    public CheckoutResponse processMultiTenderPayment(CheckoutRequest request) {
        log.info("Memproses pembayaran multi-tender untuk ownerId={}, total={} {}",
                request.getOwnerId(), request.getTotalAmount(), request.getCurrency());

        ReservedIdempotencyKeys.reject(request.getIdempotencyKey());

        // 1. Tender adalah sumber kebenaran pembagian saldo, bukan field currency.
        Map<Currency, BigDecimal> tenderByCurrency = groupTendersByCurrency(request);
        validateTenderTotal(request, tenderByCurrency);

        // Tanpa ini pelanggan bisa menciptakan akun toko lewat merchantId sembarang.
        if (!locationRepository.existsByLedgerOwnerIdAndStatus(request.getMerchantId(), Location.ACTIVE)) {
            throw new IllegalArgumentException("Toko tidak terdaftar: " + request.getMerchantId());
        }

        // 2. Ambil atau buat akaun pelanggan + merchant untuk SETIAP mata uang yang terlibat.
        Map<Currency, Account> customerAccounts = new LinkedHashMap<>();
        Map<Currency, Account> merchantAccounts = new LinkedHashMap<>();
        for (Currency currency : tenderByCurrency.keySet()) {
            customerAccounts.put(currency, getOrCreateCustomerAccount(request.getOwnerId(), currency));
            merchantAccounts.put(currency, getOrCreateMerchantAccount(request.getMerchantId(), currency));
        }

        // 3. Kunci semua akaun dalam urutan deterministik (cegah deadlock).
        List<Account> accountsToLock = new ArrayList<>();
        accountsToLock.addAll(customerAccounts.values());
        accountsToLock.addAll(merchantAccounts.values());
        lockAccountsForUpdate(accountsToLock.toArray(new Account[0]));

        // Redis bisa kehilangan respons yang tersimpan; jurnal tidak. Dicek setelah akun terkunci
        // dan sebelum saldo divalidasi, supaya pembayaran yang sudah masuk tidak dijawab gagal.
        Optional<JournalTransaction> paid =
                journalTransactionRepository.findByIdempotencyKey(request.getIdempotencyKey());
        if (paid.isPresent()) {
            return replayPayment(paid.get(), request, tenderByCurrency, customerAccounts, merchantAccounts);
        }

        // 4. Validasi status + saldo per mata uang sebelum menulis apa pun.
        for (Map.Entry<Currency, BigDecimal> entry : tenderByCurrency.entrySet()) {
            Account customer = customerAccounts.get(entry.getKey());
            Account merchant = merchantAccounts.get(entry.getKey());

            ensureActive(customer);
            ensureActive(merchant);
            // Uang hanya mengalir dari dompet pelanggan ke merchant. Tanpa ini, dua akun bisa
            // saling membayar bolak-balik dan mencetak poin tanpa biaya.
            if (customer.getAccountType() != AccountType.LIABILITY
                    || merchant.getAccountType() != AccountType.REVENUE) {
                throw new IllegalArgumentException(
                        "Checkout hanya bisa dari dompet pelanggan ke akun merchant");
            }

            if (customer.getBalance().compareTo(entry.getValue()) < 0) {
                throw new InsufficientBalanceException(
                        String.format("Balans %s tidak mencukupi. Tersedia: %s, Diperlukan: %s",
                                entry.getKey(), customer.getBalance(), entry.getValue()));
            }
        }

        // 5. Buat JournalTransaction
        JournalTransaction journal = JournalTransaction.builder()
                .idempotencyKey(request.getIdempotencyKey())
                .referenceType(ReferenceType.PAYMENT)
                .description(String.format("Pembayaran multi-tender untuk owner %s kepada merchant %s",
                        request.getOwnerId(), request.getMerchantId()))
                .build();
        journal = journalTransactionRepository.save(journal);

        // 6. Satu pasang DEBIT/CREDIT per mata uang, lalu update saldo masing-masing.
        Map<Currency, BigDecimal> balances = new LinkedHashMap<>();
        for (Map.Entry<Currency, BigDecimal> entry : tenderByCurrency.entrySet()) {
            Currency currency = entry.getKey();
            BigDecimal amount = entry.getValue();
            Account customer = customerAccounts.get(currency);
            Account merchant = merchantAccounts.get(currency);

            journal.addLedgerEntry(LedgerEntry.builder()
                    .journalTransaction(journal)
                    .account(customer)
                    .entryType(EntryType.DEBIT)
                    .amount(amount)
                    .build());

            journal.addLedgerEntry(LedgerEntry.builder()
                    .journalTransaction(journal)
                    .account(merchant)
                    .entryType(EntryType.CREDIT)
                    .amount(amount)
                    .build());

            customer.setBalance(customer.getBalance().subtract(amount));
            merchant.setBalance(merchant.getBalance().add(amount));

            accountRepository.save(customer);
            accountRepository.save(merchant);

            balances.put(currency, customer.getBalance());
        }

        journalTransactionRepository.save(journal);

        // 7. Bagian yang dibayar dengan IDR menghasilkan poin
        enqueuePoints(journal, request.getOwnerId(), tenderByCurrency.getOrDefault(Currency.IDR, BigDecimal.ZERO));

        return paymentResponse(journal, request, tenderByCurrency, balances, LocalDateTime.now());
    }

    private void enqueuePoints(JournalTransaction payment, String ownerId, BigDecimal idr) {
        BigDecimal points = pointsFor(idr);
        if (points.signum() <= 0) {
            return;
        }
        // Ditulis ke outbox dalam transaksi yang sama; relay akan mengirim ke Kafka
        outboxService.enqueue(PointsAwardedEvent.TOPIC, "JOURNAL_TRANSACTION", payment.getId().toString(),
                "POINTS_AWARDED", PointsAwardedEvent.builder()
                        .transactionId(payment.getId().toString())
                        .ownerId(ownerId)
                        .currency(Currency.A_POIN)
                        .amount(points)
                        .awardedAt(LocalDateTime.now())
                        .description("A_Poin dari pembayaran IDR")
                        .build());
    }

    @Override
    @Transactional
    @Timed(value = "ledger.order-payment", description = "Latency jurnal pembayaran pesanan")
    public UUID payOrder(Payment payment) {
        List<Posting> postings = new ArrayList<>();
        if (payment.idr().signum() > 0) {
            postings.add(new Posting(getOrCreateCustomerAccount(payment.customerId(), Currency.IDR),
                    EntryType.DEBIT, payment.idr()));
        }
        if (payment.subsidy().signum() > 0) {
            postings.add(new Posting(subsidyAccount(payment.storeId()), EntryType.DEBIT, payment.subsidy()));
        }
        BigDecimal storeIdr = payment.idr().add(payment.subsidy());
        if (storeIdr.signum() > 0) {
            postings.add(new Posting(getOrCreateMerchantAccount(payment.storeId(), Currency.IDR),
                    EntryType.CREDIT, storeIdr));
        }
        if (payment.points().signum() > 0) {
            postings.add(new Posting(getOrCreateCustomerAccount(payment.customerId(), Currency.A_POIN),
                    EntryType.DEBIT, payment.points()));
            postings.add(new Posting(getOrCreateMerchantAccount(payment.storeId(), Currency.A_POIN),
                    EntryType.CREDIT, payment.points()));
        }
        lockAccountsForUpdate(postings.stream().map(Posting::account).toArray(Account[]::new));
        // Setelah akunnya terkunci, jadi permintaan kembar melihat jurnal yang baru saja selesai.
        Optional<JournalTransaction> earlier =
                journalTransactionRepository.findByIdempotencyKey(ORDER_PAYMENT_KEY_PREFIX + payment.orderId());
        if (earlier.isPresent()) {
            return earlier.get().getId();
        }
        for (Posting posting : postings) {
            Account account = posting.account();
            ensureActive(account);
            boolean wallet = posting.type() == EntryType.DEBIT && account.getAccountType() != AccountType.EXPENSE;
            if (wallet && account.getAccountType() != AccountType.LIABILITY) {
                throw new IllegalArgumentException("Pesanan hanya bisa dibayar dari dompet pelanggan");
            }
            if (wallet && account.getBalance().compareTo(posting.amount()) < 0) {
                throw new InsufficientBalanceException(String.format("Balans %s tidak mencukupi. Tersedia: %s, Diperlukan: %s",
                        account.getCurrency(), account.getBalance(), posting.amount()));
            }
        }
        JournalTransaction journal = post(ORDER_PAYMENT_KEY_PREFIX + payment.orderId(), ReferenceType.PAYMENT, null,
                "Pembayaran pesanan " + payment.orderNumber(), postings);
        enqueuePoints(journal, payment.customerId(), payment.idr());
        return journal.getId();
    }

    @Override
    @Transactional
    public Refunded refundOrder(Refund refund) {
        // Pembayaran dikunci lebih dulu, supaya tidak berbalapan dengan pemberian poinnya.
        JournalTransaction payment = journalTransactionRepository.findByIdForUpdate(refund.paymentId())
                .orElseThrow(() -> new EntityNotFoundException("Transaksi tidak ditemukan: " + refund.paymentId()));
        Optional<JournalTransaction> earlier =
                journalTransactionRepository.findByIdempotencyKey(ORDER_REFUND_KEY_PREFIX + refund.refundId());
        if (earlier.isPresent()) {
            return new Refunded(earlier.get().getId(), journalTransactionRepository
                    .findByIdempotencyKey(ORDER_REVOKE_KEY_PREFIX + refund.refundId())
                    .map(revoked -> sumEntries(ledgerEntryRepository.findByJournalTransactionId(revoked.getId()),
                            EntryType.DEBIT)).orElse(BigDecimal.ZERO));
        }
        // Dibaca sebelum menulis: kueri di antara dua jurnal akan menyimpan saldo setengah jadi.
        UUID rewardId = findReward(payment.getId()).map(JournalTransaction::getId).orElse(null);
        BigDecimal points = rewardId == null ? BigDecimal.ZERO
                : pointsToRevoke(payment.getId(), rewardId, refund.idr());

        Account wallet = getOrCreateCustomerAccount(refund.customerId(), Currency.IDR);
        Account pointsWallet = getOrCreateCustomerAccount(refund.customerId(), Currency.A_POIN);
        List<Posting> postings = new ArrayList<>();
        if (refund.idr().signum() > 0) {
            postings.add(new Posting(wallet, EntryType.CREDIT, refund.idr()));
        }
        BigDecimal storeIdr = refund.idr().add(refund.subsidy());
        if (storeIdr.signum() > 0) {
            postings.add(new Posting(getOrCreateMerchantAccount(refund.storeId(), Currency.IDR),
                    EntryType.DEBIT, storeIdr));
        }
        if (refund.subsidy().signum() > 0) {
            postings.add(new Posting(subsidyAccount(refund.storeId()), EntryType.CREDIT, refund.subsidy()));
        }
        if (refund.points().signum() > 0) {
            postings.add(new Posting(pointsWallet, EntryType.CREDIT, refund.points()));
            postings.add(new Posting(getOrCreateMerchantAccount(refund.storeId(), Currency.A_POIN),
                    EntryType.DEBIT, refund.points()));
        }
        // Bila poinnya sudah terpakai, saldo poin menjadi negatif dan tertutup oleh poin berikutnya.
        List<Posting> revoked = new ArrayList<>();
        if (points.signum() > 0) {
            revoked.add(new Posting(pointsWallet, EntryType.DEBIT, points));
            revoked.add(new Posting(getOrCreatePromoPool(), EntryType.CREDIT, points));
        }
        lockAccountsForUpdate(Stream.concat(postings.stream(), revoked.stream())
                .map(Posting::account).toArray(Account[]::new));

        JournalTransaction journal = post(ORDER_REFUND_KEY_PREFIX + refund.refundId(), ReferenceType.REFUND, payment.getId(),
                "Pengembalian pesanan " + refund.orderNumber(), postings);
        if (!revoked.isEmpty()) {
            post(ORDER_REVOKE_KEY_PREFIX + refund.refundId(), ReferenceType.REFUND, rewardId,
                    "Penarikan poin karena pengembalian pesanan " + refund.orderNumber(), revoked);
        }
        return new Refunded(journal.getId(), points);
    }

    /**
     * Poin yang masih dipegang pembeli dari pembayaran ini, dikurangi yang tetap menjadi haknya setelah
     * {@code refundNow}. Dihitung dari ledger, jadi benar walau poinnya baru diberikan di antara dua pengembalian.
     */
    private BigDecimal pointsToRevoke(UUID paymentId, UUID rewardId, BigDecimal refundNow) {
        BigDecimal held = sumEntries(ledgerEntryRepository.findByJournalTransactionId(rewardId), EntryType.CREDIT)
                .subtract(sumReversals(rewardId, EntryType.DEBIT, entry -> true));
        BigDecimal deserved = pointsFor(netIdrPaid(paymentId).subtract(refundNow));
        return held.subtract(deserved).max(BigDecimal.ZERO);
    }

    /** Uang pembeli yang masih ada di pembayaran ini setelah semua pengembaliannya. */
    private BigDecimal netIdrPaid(UUID paymentId) {
        return sumEntries(ledgerEntryRepository.findByJournalTransactionId(paymentId).stream()
                .filter(LedgerServiceImpl::isWalletIdr).toList(), EntryType.DEBIT)
                .subtract(sumReversals(paymentId, EntryType.CREDIT, LedgerServiceImpl::isWalletIdr));
    }

    private BigDecimal sumReversals(UUID originalId, EntryType type, Predicate<LedgerEntry> filter) {
        return journalTransactionRepository.findByReversalOfIdIn(List.of(originalId)).stream()
                .map(journal -> sumEntries(journal.getLedgerEntries().stream().filter(filter).toList(), type))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static boolean isWalletIdr(LedgerEntry entry) {
        return entry.getAccount().getCurrency() == Currency.IDR
                && entry.getAccount().getAccountType() == AccountType.LIABILITY;
    }

    private record Posting(Account account, EntryType type, BigDecimal amount) {
    }

    /** Menulis satu jurnal dan memperbarui saldo akun yang sudah dikunci. */
    private JournalTransaction post(String key, ReferenceType type, UUID reversalOf, String description,
                                    List<Posting> postings) {
        JournalTransaction journal = journalTransactionRepository.save(JournalTransaction.builder()
                .idempotencyKey(key).referenceType(type).reversalOfId(reversalOf).description(description).build());
        for (Posting posting : postings) {
            Account account = posting.account();
            journal.addLedgerEntry(LedgerEntry.builder().journalTransaction(journal).account(account)
                    .entryType(posting.type()).amount(posting.amount()).build());
            account.setBalance(posting.type() == EntryType.CREDIT
                    ? account.getBalance().add(posting.amount())
                    : account.getBalance().subtract(posting.amount()));
            accountRepository.save(account);
        }
        return journalTransactionRepository.save(journal);
    }

    private Account subsidyAccount(String storeId) {
        return getOrCreate(SUBSIDY_OWNER_PREFIX + storeId, "Potongan voucher - " + storeId, AccountType.EXPENSE,
                Currency.IDR);
    }

    private CheckoutResponse paymentResponse(JournalTransaction journal, CheckoutRequest request,
                                             Map<Currency, BigDecimal> tenderByCurrency,
                                             Map<Currency, BigDecimal> balances, LocalDateTime processedAt) {
        Currency primaryCurrency = resolvePrimaryCurrency(request, tenderByCurrency);
        return CheckoutResponse.builder()
                .transactionId(journal.getId())
                .ownerId(request.getOwnerId())
                .merchantId(request.getMerchantId())
                .currency(primaryCurrency)
                .totalAmount(request.getTotalAmount())
                .balanceRemaining(balances.get(primaryCurrency))
                .balances(balances)
                .pointsEarned(pointsFor(tenderByCurrency.getOrDefault(Currency.IDR, BigDecimal.ZERO)))
                .processedAt(processedAt)
                .status("SUCCESS")
                .build();
    }

    /**
     * Menjawab ulang pembayaran yang sudah tercatat. Kunci yang sama untuk pembayaran lain ditolak.
     */
    private CheckoutResponse replayPayment(JournalTransaction paid, CheckoutRequest request,
                                           Map<Currency, BigDecimal> tenderByCurrency,
                                           Map<Currency, Account> customerAccounts,
                                           Map<Currency, Account> merchantAccounts) {
        List<LedgerEntry> entries = ledgerEntryRepository.findByJournalTransactionId(paid.getId());
        boolean samePayment = paid.getReferenceType() == ReferenceType.PAYMENT
                && entries.size() == tenderByCurrency.size() * 2
                && tenderByCurrency.entrySet().stream().allMatch(tender ->
                        hasEntry(entries, EntryType.DEBIT, customerAccounts.get(tender.getKey()), tender.getValue())
                                && hasEntry(entries, EntryType.CREDIT,
                                        merchantAccounts.get(tender.getKey()), tender.getValue()));
        if (!samePayment) {
            throw new IdempotencyRejectedException("Kunci idempotency " + request.getIdempotencyKey()
                    + " sudah digunakan untuk permintaan lain");
        }

        Map<Currency, BigDecimal> balances = new LinkedHashMap<>();
        customerAccounts.forEach((currency, account) -> balances.put(currency, account.getBalance()));
        return paymentResponse(paid, request, tenderByCurrency, balances, paid.getCreatedAt());
    }

    private static boolean hasEntry(List<LedgerEntry> entries, EntryType type, Account account, BigDecimal amount) {
        return entries.stream().anyMatch(entry -> entry.getEntryType() == type
                && entry.getAccount().getId().equals(account.getId())
                && entry.getAmount().compareTo(amount) == 0);
    }

    private static BigDecimal pointsFor(BigDecimal idrAmount) {
        return idrAmount.divideToIntegralValue(IDR_PER_POINT).setScale(0, RoundingMode.DOWN);
    }

    @Override
    @Transactional
    public boolean awardPoints(UUID paymentId) {
        // Kunci jurnal pembayaran: refund dan event ganda untuk pembayaran yang sama harus antre.
        JournalTransaction payment = journalTransactionRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new EntityNotFoundException("Transaksi tidak ditemukan: " + paymentId));
        if (payment.getReferenceType() != ReferenceType.PAYMENT) {
            throw new IllegalArgumentException("Poin hanya diberikan untuk transaksi PAYMENT: " + paymentId);
        }
        if (findReward(paymentId).isPresent()) {
            return false;
        }

        // Jumlah dihitung dari ledger, bukan dari isi event.
        BigDecimal points = pointsFor(netIdrPaid(paymentId));
        if (points.signum() <= 0) {
            return false;
        }

        String ownerId = ledgerEntryRepository.findByJournalTransactionId(paymentId).stream()
                .filter(e -> e.getEntryType() == EntryType.DEBIT && isWalletIdr(e))
                .findFirst().orElseThrow().getAccount().getOwnerId();
        Account customer = getOrCreateCustomerAccount(ownerId, Currency.A_POIN);
        Account promoPool = getOrCreatePromoPool();
        lockAccountsForUpdate(customer, promoPool);

        JournalTransaction reward = journalTransactionRepository.save(JournalTransaction.builder()
                .idempotencyKey(REWARD_KEY_PREFIX + paymentId)
                .referenceType(ReferenceType.REWARD)
                .description("Poin dari transaksi " + paymentId)
                .build());
        reward.addLedgerEntry(LedgerEntry.builder()
                .journalTransaction(reward).account(promoPool)
                .entryType(EntryType.DEBIT).amount(points).build());
        reward.addLedgerEntry(LedgerEntry.builder()
                .journalTransaction(reward).account(customer)
                .entryType(EntryType.CREDIT).amount(points).build());

        promoPool.setBalance(promoPool.getBalance().subtract(points));
        customer.setBalance(customer.getBalance().add(points));
        accountRepository.save(promoPool);
        accountRepository.save(customer);
        journalTransactionRepository.save(reward);

        log.info("{} A_Poin dikreditkan ke {} untuk transaksi {}", points, ownerId, paymentId);
        return true;
    }

    private Optional<JournalTransaction> findReward(UUID paymentId) {
        return journalTransactionRepository.findByIdempotencyKey(REWARD_KEY_PREFIX + paymentId)
                .filter(journal -> journal.getReferenceType() == ReferenceType.REWARD);
    }

    /**
     * Mengelompokkan tender per mata uang. Tender dengan mata uang sama dijumlahkan.
     */
    private Map<Currency, BigDecimal> groupTendersByCurrency(CheckoutRequest request) {
        if (request.getTenders() == null || request.getTenders().isEmpty()) {
            throw new IllegalArgumentException("Minimal satu tender wajib disediakan");
        }

        Map<Currency, BigDecimal> grouped = new LinkedHashMap<>();
        for (CheckoutRequest.TenderDetail tender : request.getTenders()) {
            if (tender.getCurrency() == null || tender.getAmount() == null) {
                throw new IllegalArgumentException("Setiap tender wajib memiliki currency dan amount");
            }
            if (tender.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("Jumlah tender harus lebih besar dari nol");
            }
            grouped.merge(tender.getCurrency(), tender.getAmount(), BigDecimal::add);
        }
        return grouped;
    }

    /**
     * Memastikan total tender sama dengan totalAmount agar tidak ada selisih
     * yang tidak tercatat di ledger.
     */
    private void validateTenderTotal(CheckoutRequest request, Map<Currency, BigDecimal> tenderByCurrency) {
        BigDecimal tenderTotal = tenderByCurrency.values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        if (tenderTotal.compareTo(request.getTotalAmount()) != 0) {
            throw new IllegalArgumentException(String.format(
                    "Total tender (%s) tidak sama dengan totalAmount (%s)",
                    tenderTotal, request.getTotalAmount()));
        }
    }

    /**
     * Mata uang utama untuk response: pakai request.currency bila terlibat,
     * jika tidak pakai mata uang tender pertama.
     */
    private Currency resolvePrimaryCurrency(CheckoutRequest request, Map<Currency, BigDecimal> tenderByCurrency) {
        Currency requested = request.getCurrency();
        if (requested != null && tenderByCurrency.containsKey(requested)) {
            return requested;
        }
        return tenderByCurrency.keySet().iterator().next();
    }

    @Override
    @Transactional
    @Idempotent
    @Timed(value = "ledger.redeem", description = "Latency redeem flash sale")
    public CheckoutResponse redeemFlashSale(String ownerId, UUID voucherId, Integer points, String idempotencyKey) {
        // Poin negatif akan menambah saldo pelanggan; nol tidak bermakna.
        if (points == null || points <= 0) {
            throw new IllegalArgumentException("Jumlah poin harus lebih besar dari nol");
        }

        log.info("Flash sale redemption: ownerId={}, voucherId={}, points={}", ownerId, voucherId, points);

        Account customerAccount = getOrCreateCustomerAccount(ownerId, Currency.A_POIN);

        // Kunci akaun pelanggan + pool promosi dengan urutan deterministik
        Account promoPool = getOrCreatePromoPool();
        lockAccountsForUpdate(customerAccount, promoPool);
        ensureActive(customerAccount);
        ensureActive(promoPool);

        BigDecimal pointsBigDecimal = BigDecimal.valueOf(points);
        if (customerAccount.getBalance().compareTo(pointsBigDecimal) < 0) {
            throw new InsufficientBalanceException(
                    String.format("A_Poin tidak mencukupi. Tersedia: %s, Diperlukan: %s",
                            customerAccount.getBalance(), pointsBigDecimal));
        }

        JournalTransaction journal = JournalTransaction.builder()
                .idempotencyKey(idempotencyKey)
                .referenceType(ReferenceType.REDEMPTION)
                .description(String.format("Flash sale redemption voucher %s", voucherId))
                .build();
        journal = journalTransactionRepository.save(journal);

        LedgerEntry debitEntry = LedgerEntry.builder()
                .journalTransaction(journal)
                .account(customerAccount)
                .entryType(EntryType.DEBIT)
                .amount(pointsBigDecimal)
                .build();

        // System promo pool (EXPENSE) menerima credit
        LedgerEntry creditEntry = LedgerEntry.builder()
                .journalTransaction(journal)
                .account(promoPool)
                .entryType(EntryType.CREDIT)
                .amount(pointsBigDecimal)
                .build();

        journal.addLedgerEntry(debitEntry);
        journal.addLedgerEntry(creditEntry);

        customerAccount.setBalance(customerAccount.getBalance().subtract(pointsBigDecimal));
        promoPool.setBalance(promoPool.getBalance().add(pointsBigDecimal));

        accountRepository.save(customerAccount);
        accountRepository.save(promoPool);
        journalTransactionRepository.save(journal);

        return CheckoutResponse.builder()
                .transactionId(journal.getId())
                .ownerId(ownerId)
                .merchantId("system")
                .currency(Currency.A_POIN)
                .totalAmount(pointsBigDecimal)
                .balanceRemaining(customerAccount.getBalance())
                .balances(Map.of(Currency.A_POIN, customerAccount.getBalance()))
                .processedAt(LocalDateTime.now())
                .status("SUCCESS")
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<MutationResponse> getAccountMutations(UUID accountId, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        Page<LedgerEntry> mutations = ledgerEntryRepository.findByAccountId(accountId, pageable);

        List<MutationResponse> content = mutations.getContent().stream()
                .map(entry -> MutationResponse.builder()
                        .id(entry.getId())
                        .transactionId(entry.getJournalTransaction().getId())
                        .accountId(entry.getAccount().getId())
                        .entryType(entry.getEntryType())
                        .amount(entry.getAmount())
                        .description(entry.getJournalTransaction().getDescription())
                        .createdAt(entry.getCreatedAt())
                        .build())
                .toList();

        return PageResponse.<MutationResponse>builder()
                .content(content)
                .page(PageResponse.PageMetadata.builder()
                        .number(mutations.getNumber())
                        .size(mutations.getSize())
                        .totalElements(mutations.getTotalElements())
                        .totalPages(mutations.getTotalPages())
                        .first(mutations.isFirst())
                        .last(mutations.isLast())
                        .numberOfElements(mutations.getNumberOfElements())
                        .build())
                .sort(List.of(PageResponse.SortInfo.builder()
                        .field("createdAt")
                        .direction("DESC")
                        .build()))
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<TransactionSummaryResponse> listTransactions(
            int page, int size, String referenceType, UUID accountId,
            java.time.LocalDate from, java.time.LocalDate to, String ownerId) {

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        Specification<JournalTransaction> specification = buildTransactionSpecification(
                referenceType, accountId, from, to, ownerId);

        Page<JournalTransaction> transactions = journalTransactionRepository.findAll(specification, pageable);

        Map<UUID, List<JournalTransaction>> reversals = findReversals(
                transactions.getContent().stream().map(JournalTransaction::getId).toList());
        List<TransactionSummaryResponse> content = transactions.getContent().stream()
                .map(journal -> toSummary(journal, reversals.getOrDefault(journal.getId(), List.of())))
                .toList();

        PageResponse.PageMetadata metadata = PageResponse.PageMetadata.builder()
                .number(transactions.getNumber())
                .size(transactions.getSize())
                .totalElements(transactions.getTotalElements())
                .totalPages(transactions.getTotalPages())
                .first(transactions.isFirst())
                .last(transactions.isLast())
                .numberOfElements(transactions.getNumberOfElements())
                .build();

        return PageResponse.<TransactionSummaryResponse>builder()
                .content(content)
                .page(metadata)
                .sort(List.of(PageResponse.SortInfo.builder()
                        .field("createdAt")
                        .direction("DESC")
                        .build()))
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public TransactionDetailResponse getTransaction(UUID transactionId) {
        JournalTransaction journal = journalTransactionRepository.findById(transactionId)
                .orElseThrow(() -> new EntityNotFoundException("Transaksi tidak ditemukan: " + transactionId));

        List<LedgerEntry> entries = ledgerEntryRepository.findByJournalTransactionId(transactionId);

        BigDecimal totalDebit = entries.stream()
                .filter(e -> e.getEntryType() == EntryType.DEBIT)
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalCredit = entries.stream()
                .filter(e -> e.getEntryType() == EntryType.CREDIT)
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<JournalTransaction> reversals = findReversals(List.of(transactionId))
                .getOrDefault(transactionId, List.of());

        List<TransactionDetailResponse.Entry> entryDtos = entries.stream()
                .map(e -> TransactionDetailResponse.Entry.builder()
                        .id(e.getId())
                        .accountId(e.getAccount().getId())
                        .ownerId(e.getAccount().getOwnerId())
                        .accountType(e.getAccount().getAccountType())
                        .currency(e.getAccount().getCurrency())
                        .entryType(e.getEntryType())
                        .amount(e.getAmount())
                        .createdAt(e.getCreatedAt())
                        .build())
                .toList();

        return TransactionDetailResponse.builder()
                .id(journal.getId())
                .idempotencyKey(journal.getIdempotencyKey())
                .referenceType(journal.getReferenceType())
                .description(journal.getDescription())
                .createdAt(journal.getCreatedAt())
                .ownerId(walletOwner(entries))
                .totalDebit(totalDebit)
                .totalCredit(totalCredit)
                .balanced(totalDebit.compareTo(totalCredit) == 0)
                .reversedById(fullReversal(amount(entries), reversals))
                .refundedAmount(refunded(reversals))
                .entries(entryDtos)
                .build();
    }

    @Override
    @Transactional
    @Idempotent
    public ReversalResponse reverseTransaction(UUID transactionId, String reason) {
        // Voucher yang sudah memotong belanja tidak bisa ditukar kembali menjadi poin.
        if (voucherRedemptionRepository.lockAndCheckUsed(transactionId).orElse(false)) {
            throw new IllegalArgumentException("Voucher dari penukaran ini sudah dipakai di pesanan");
        }
        // Kunci jurnal asal agar refund tidak berbalapan dengan pemberian poin atau refund lain.
        JournalTransaction original = journalTransactionRepository.findByIdForUpdate(transactionId)
                .orElseThrow(() -> new EntityNotFoundException("Transaksi tidak ditemukan: " + transactionId));

        if (original.getReferenceType() == ReferenceType.REFUND) {
            throw new IllegalArgumentException("Transaksi refund tidak dapat dibalik lagi");
        }
        if (original.getIdempotencyKey().startsWith(ORDER_PAYMENT_KEY_PREFIX)) {
            throw new IllegalArgumentException(
                    "Pembayaran pesanan dikembalikan lewat pengajuan di pesanannya, supaya stoknya ikut kembali");
        }
        if (journalTransactionRepository.existsByReversalOfId(transactionId)) {
            throw new IllegalArgumentException("Transaksi " + transactionId + " sudah pernah dibalik");
        }

        List<LedgerEntry> originalEntries = ledgerEntryRepository.findByJournalTransactionId(transactionId);
        if (originalEntries.isEmpty()) {
            throw new IllegalArgumentException("Transaksi tidak memiliki entri ledger");
        }

        // Poin yang didapat dari pembayaran ini ikut ditarik. Bila sudah terpakai, saldo poin
        // menjadi negatif dan tertutup oleh poin berikutnya.
        Optional<JournalTransaction> reward = original.getReferenceType() == ReferenceType.PAYMENT
                ? findReward(transactionId)
                        .filter(r -> !journalTransactionRepository.existsByReversalOfId(r.getId()))
                : Optional.empty();
        List<LedgerEntry> rewardEntries = reward
                .map(r -> ledgerEntryRepository.findByJournalTransactionId(r.getId()))
                .orElse(List.of());

        // Dompet A_POIN bisa muncul di kedua jurnal: kunci dan ubah lewat satu instance saja.
        Map<UUID, Account> accounts = Stream.concat(originalEntries.stream(), rewardEntries.stream())
                .map(LedgerEntry::getAccount)
                .distinct()
                .collect(Collectors.toMap(Account::getId, Function.identity()));
        lockAccountsForUpdate(accounts.values().toArray(new Account[0]));

        JournalTransaction reversal = postReversal(original, originalEntries, accounts,
                String.format("Reversal untuk transaksi %s: %s", transactionId, reason));
        reward.ifPresent(r -> postReversal(r, rewardEntries, accounts,
                "Penarikan poin karena refund transaksi " + transactionId));

        accounts.values().forEach(accountRepository::save);

        BigDecimal totalDebit = sumEntries(reversal.getLedgerEntries(), EntryType.DEBIT);
        BigDecimal totalCredit = sumEntries(reversal.getLedgerEntries(), EntryType.CREDIT);
        BigDecimal pointsRevoked = sumEntries(rewardEntries, EntryType.CREDIT);

        log.info("Transaksi {} dibalik oleh {} (total debit={}, credit={}, poin ditarik={})",
                transactionId, reversal.getId(), totalDebit, totalCredit, pointsRevoked);

        return ReversalResponse.builder()
                .originalTransactionId(transactionId)
                .reversalTransactionId(reversal.getId())
                .referenceType(ReferenceType.REFUND)
                .totalDebit(totalDebit)
                .totalCredit(totalCredit)
                .pointsRevoked(pointsRevoked)
                .reason(reason)
                .processedAt(LocalDateTime.now())
                .status("REVERSED")
                .build();
    }

    /** Membuat jurnal REFUND dengan entri kebalikan dan memperbarui saldo akun yang sudah dikunci. */
    private JournalTransaction postReversal(JournalTransaction original, List<LedgerEntry> entries,
                                            Map<UUID, Account> lockedAccounts, String description) {
        JournalTransaction reversal = journalTransactionRepository.save(JournalTransaction.builder()
                .idempotencyKey("REVERSAL-" + original.getId())
                .referenceType(ReferenceType.REFUND)
                .reversalOfId(original.getId())
                .description(description)
                .build());

        for (LedgerEntry entry : entries) {
            Account account = lockedAccounts.get(entry.getAccount().getId());
            boolean wasDebit = entry.getEntryType() == EntryType.DEBIT;
            reversal.addLedgerEntry(LedgerEntry.builder()
                    .journalTransaction(reversal)
                    .account(account)
                    .entryType(wasDebit ? EntryType.CREDIT : EntryType.DEBIT)
                    .amount(entry.getAmount())
                    .build());
            account.setBalance(wasDebit
                    ? account.getBalance().add(entry.getAmount())
                    : account.getBalance().subtract(entry.getAmount()));
        }
        return journalTransactionRepository.save(reversal);
    }

    private static BigDecimal sumEntries(List<LedgerEntry> entries, EntryType type) {
        return entries.stream()
                .filter(e -> e.getEntryType() == type)
                .map(LedgerEntry::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Specification<JournalTransaction> buildTransactionSpecification(
            String referenceType, UUID accountId, java.time.LocalDate from, java.time.LocalDate to,
            String ownerId) {

        ReferenceType type = (referenceType == null || referenceType.isBlank())
                ? null : parseReferenceType(referenceType);
        LocalDateTime fromTime = from != null ? from.atStartOfDay() : null;
        LocalDateTime toTime = to != null ? to.atTime(23, 59, 59) : null;

        return (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> predicates = new java.util.ArrayList<>();

            if (type != null) {
                predicates.add(cb.equal(root.get("referenceType"), type));
            }
            if (fromTime != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromTime));
            }
            if (toTime != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), toTime));
            }
            if (accountId != null && query != null) {
                var subquery = query.subquery(UUID.class);
                var entryRoot = subquery.from(LedgerEntry.class);
                subquery.select(entryRoot.get("journalTransaction").get("id"))
                        .where(cb.equal(entryRoot.get("account").get("id"), accountId));
                predicates.add(root.get("id").in(subquery));
            }
            if (ownerId != null && query != null) {
                var subquery = query.subquery(UUID.class);
                var entryRoot = subquery.from(LedgerEntry.class);
                subquery.select(entryRoot.get("journalTransaction").get("id"))
                        .where(cb.equal(entryRoot.get("account").get("ownerId"), ownerId));
                predicates.add(root.get("id").in(subquery));
            }

            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };
    }

    /** Id transaksi asal ke jurnal pengembaliannya, terlama lebih dulu. */
    private Map<UUID, List<JournalTransaction>> findReversals(List<UUID> transactionIds) {
        if (transactionIds.isEmpty()) {
            return Map.of();
        }
        return journalTransactionRepository.findByReversalOfIdIn(transactionIds).stream()
                .sorted(Comparator.comparing(JournalTransaction::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .collect(Collectors.groupingBy(JournalTransaction::getReversalOfId));
    }

    private static UUID fullReversal(BigDecimal amount, List<JournalTransaction> reversals) {
        return reversals.isEmpty() || refunded(reversals).compareTo(amount) < 0
                ? null : reversals.getLast().getId();
    }

    private static BigDecimal refunded(List<JournalTransaction> reversals) {
        return reversals.stream().map(journal -> amount(journal.getLedgerEntries()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Nilai transaksi bagi pemilik dompetnya. Potongan voucher dari kantor pusat bukan uang pembeli. */
    private static BigDecimal amount(Collection<LedgerEntry> entries) {
        return entries.stream()
                .map(e -> {
                    boolean subsidy = e.getAccount().getOwnerId().startsWith(SUBSIDY_OWNER_PREFIX);
                    boolean debit = e.getEntryType() == EntryType.DEBIT;
                    return debit == subsidy ? BigDecimal.ZERO : subsidy ? e.getAmount().negate() : e.getAmount();
                })
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Pelanggan didahulukan; toko (REVENUE) hanya bila tidak ada dompet pelanggan di jurnal ini. */
    private static String walletOwner(Collection<LedgerEntry> entries) {
        List<Account> accounts = entries.stream()
                .map(LedgerEntry::getAccount)
                .filter(account -> !account.getOwnerId().startsWith("system"))
                .toList();
        return accounts.stream()
                .filter(account -> account.getAccountType() != AccountType.REVENUE)
                .findFirst()
                .or(() -> accounts.stream().findFirst())
                .map(Account::getOwnerId)
                .orElse(null);
    }

    private TransactionSummaryResponse toSummary(JournalTransaction journal, List<JournalTransaction> reversals) {
        BigDecimal totalAmount = amount(journal.getLedgerEntries());

        return TransactionSummaryResponse.builder()
                .id(journal.getId())
                .idempotencyKey(journal.getIdempotencyKey())
                .referenceType(journal.getReferenceType())
                .description(journal.getDescription())
                .createdAt(journal.getCreatedAt())
                .entryCount(journal.getLedgerEntries().size())
                .totalAmount(totalAmount)
                .ownerId(walletOwner(journal.getLedgerEntries()))
                .payerId(journal.getLedgerEntries().stream()
                        .filter(e -> e.getEntryType() == EntryType.DEBIT)
                        .map(e -> e.getAccount().getOwnerId())
                        .min(Comparator.comparing(owner -> owner.startsWith("system"))).orElse(null))
                .reversedById(fullReversal(totalAmount, reversals))
                .refundedAmount(refunded(reversals))
                .build();
    }

    private ReferenceType parseReferenceType(String raw) {
        try {
            return ReferenceType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(String.format(
                    "Nilai referenceType tidak valid: '%s'. Pilihan yang tersedia: %s",
                    raw, java.util.Arrays.toString(ReferenceType.values())));
        }
    }

    /* ------------------------------------------------------------------ */
    /* Helper methods                                                     */
    /* ------------------------------------------------------------------ */

    /**
     * Mengunci akaun dengan {@code SELECT ... FOR UPDATE} dalam urutan UUID menaik.
     * <p>
     * Urutan yang konsisten untuk semua transaksi mencegah deadlock ketika dua
     * transaksi menyentuh pasangan akaun yang sama dengan arah berbeda.
     * <p>
     * {@code flush()} diperlukan agar akaun yang baru dibuat pada transaksi ini
     * sudah memiliki row sebelum di-refresh dengan pessimistic lock (Hibernate
     * sudah mengisi {@code version=0} sebelum insert).
     */
    private void lockAccountsForUpdate(Account... accounts) {
        List<Account> targets = java.util.Arrays.stream(accounts)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .sorted(java.util.Comparator.comparing(Account::getId))
                .toList();

        if (targets.isEmpty()) {
            return;
        }

        accountRepository.flush();
        targets.forEach(accountRepository::lockForUpdate);
    }

    /**
     * Menolak transaksi bila akaun tidak berstatus ACTIVE.
     */
    private void ensureActive(Account account) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new AccountInactiveException(String.format(
                    "Akun %s (%s) berstatus %s dan tidak dapat bertransaksi",
                    account.getId(), account.getOwnerId(), account.getStatus()));
        }
    }

    private Account getOrCreateCustomerAccount(String ownerId, Currency currency) {
        return getOrCreate(ownerId, String.format("Dompet %s - %s", ownerId, currency), AccountType.LIABILITY, currency);
    }

    private Account getOrCreateMerchantAccount(String merchantId, Currency currency) {
        return getOrCreate(merchantId, String.format("Dompet Merchant %s - %s", merchantId, currency),
                AccountType.REVENUE, currency);
    }

    private Account getOrCreatePromoPool() {
        return getOrCreate("system", "Pool Promosi Sistem - A_POIN", AccountType.EXPENSE, Currency.A_POIN);
    }

    private Account getOrCreate(String ownerId, String name, AccountType type, Currency currency) {
        return accountRepository.findAccountByOwnerIdAndCurrencyCustom(ownerId, currency).orElseGet(() -> {
            accountRepository.open(ownerId, name, type.name(), currency.name());
            return accountRepository.findAccountByOwnerIdAndCurrencyCustom(ownerId, currency).orElseThrow();
        });
    }
}
