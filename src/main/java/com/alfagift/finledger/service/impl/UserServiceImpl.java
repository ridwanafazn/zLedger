package com.alfagift.finledger.service.impl;

import com.alfagift.finledger.domain.entities.Account;
import com.alfagift.finledger.domain.entities.AppUser;
import com.alfagift.finledger.domain.enums.AccountType;
import com.alfagift.finledger.domain.enums.Currency;
import com.alfagift.finledger.domain.enums.UserRole;
import com.alfagift.finledger.dto.PageResponse;
import com.alfagift.finledger.dto.RegisterRequest;
import com.alfagift.finledger.dto.TemporaryPasswordResponse;
import com.alfagift.finledger.dto.UserCreateRequest;
import com.alfagift.finledger.dto.UserResponse;
import com.alfagift.finledger.infrastructure.DuplicateUserException;
import com.alfagift.finledger.infrastructure.Idempotent;
import com.alfagift.finledger.infrastructure.config.RegistrationProperties;
import com.alfagift.finledger.infrastructure.security.RefreshTokenService;
import com.alfagift.finledger.infrastructure.security.TokenRevocationService;
import com.alfagift.finledger.repository.AccountRepository;
import com.alfagift.finledger.repository.AppUserRepository;
import com.alfagift.finledger.service.UserService;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Implementasi {@link UserService}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserServiceImpl implements UserService {

    /** Tanpa huruf dan angka yang mirip (0/o, 1/i/l), karena password sementara dibacakan atau diketik ulang. */
    private static final String TEMPORARY_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int TEMPORARY_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AppUserRepository appUserRepository;
    private final AccountRepository accountRepository;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService refreshTokenService;
    private final TokenRevocationService tokenRevocationService;
    private final RegistrationProperties registrationProperties;

    @Override
    @Transactional
    public UserResponse register(RegisterRequest request) {
        UserResponse user = createInternal(request.getUsername(), request.getPassword(), request.getEmail(),
                request.getFullName(), Set.of(UserRole.CUSTOMER));
        // Satu transaksi dengan user-nya: tidak ada akun tanpa dompet bila salah satunya gagal.
        openMissingWallets(user.getUsername());
        return user;
    }

    @Override
    @Transactional
    public void openMissingWallets(String username) {
        String ownerId = normalizeUsername(username);
        openWallet(ownerId, Currency.IDR, registrationProperties.welcomeIdr());
        openWallet(ownerId, Currency.A_POIN, registrationProperties.welcomePoints());
    }

    private void openWallet(String ownerId, Currency currency, BigDecimal openingBalance) {
        if (accountRepository.existsAccountByOwnerIdAndCurrencyCustom(ownerId, currency)) {
            return;
        }
        accountRepository.save(Account.builder()
                .ownerId(ownerId)
                .accountName("Dompet " + currency + " " + ownerId)
                .accountType(AccountType.LIABILITY)
                .currency(currency)
                .balance(openingBalance)
                .openingBalance(openingBalance)
                .build());
    }

    @Override
    @Idempotent
    @Transactional
    public UserResponse create(UserCreateRequest request, String idempotencyKey) {
        UserResponse user = createInternal(request.getUsername(), request.getPassword(), request.getEmail(),
                request.getFullName(), request.getRoles());
        if (!request.getRoles().contains(UserRole.ADMIN)) {
            openMissingWallets(user.getUsername());
        }
        return user;
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getById(UUID userId) {
        return toResponse(appUserRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + userId)));
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getByUsername(String username) {
        return toResponse(appUserRepository.findByUsername(normalizeUsername(username))
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + username)));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<UserResponse> search(UserRole role, Boolean enabled, String query, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);

        Specification<AppUser> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (role != null) {
                predicates.add(cb.equal(root.join("roles"), role));
            }
            if (enabled != null) {
                predicates.add(cb.equal(root.get("enabled"), enabled));
            }
            if (!needle.isEmpty()) {
                String pattern = "%" + needle + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("username")), pattern),
                        cb.like(cb.lower(root.get("email")), pattern),
                        cb.like(cb.lower(root.get("fullName")), pattern)));
            }
            if (cq != null) {
                cq.distinct(true);
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<AppUser> users = appUserRepository.findAll(specification, pageable);

        return PageResponse.<UserResponse>builder()
                .content(users.getContent().stream().map(this::toResponse).toList())
                .page(PageResponse.PageMetadata.builder()
                        .number(users.getNumber())
                        .size(users.getSize())
                        .totalElements(users.getTotalElements())
                        .totalPages(users.getTotalPages())
                        .first(users.isFirst())
                        .last(users.isLast())
                        .numberOfElements(users.getNumberOfElements())
                        .build())
                .sort(List.of(PageResponse.SortInfo.builder()
                        .field("createdAt")
                        .direction("DESC")
                        .build()))
                .build();
    }

    @Override
    @Transactional
    public UserResponse updateStatus(UUID userId, boolean enabled, String actorUsername) {
        AppUser user = appUserRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + userId));

        if (!enabled && user.getUsername().equals(normalizeUsername(actorUsername))) {
            throw new IllegalArgumentException("Tidak dapat menonaktifkan akun sendiri");
        }

        user.setEnabled(enabled);
        AppUser saved = appUserRepository.save(user);

        if (enabled) {
            // Token dari sebelum akun dinonaktifkan tetap mati; login baru langsung berlaku.
            tokenRevocationService.revokeIssuedBefore(saved.getUsername(), Instant.now());
            log.info("User {} diaktifkan oleh {}", saved.getUsername(), actorUsername);
        } else {
            // Cabut semua jalur akses: refresh token + access token yang masih hidup
            refreshTokenService.revokeAll(saved.getUsername());
            tokenRevocationService.revoke(saved.getUsername());
            log.info("User {} dinonaktifkan oleh {} (token dicabut)", saved.getUsername(), actorUsername);
        }

        return toResponse(saved);
    }

    // Sengaja tanpa @Transactional: token dicabut setelah password baru benar-benar tersimpan, supaya tidak
    // ada login dengan password lama di antaranya. Juga tanpa @Idempotent, karena jawabannya akan tersimpan
    // di Redis; bila jawaban hilang, admin cukup reset lagi.
    @Override
    public TemporaryPasswordResponse resetPassword(UUID userId, String actorUsername) {
        AppUser user = appUserRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + userId));
        if (user.getUsername().equals(normalizeUsername(actorUsername))) {
            throw new IllegalArgumentException("Password akun sendiri diganti lewat halaman Akun");
        }

        String temporaryPassword = RANDOM.ints(TEMPORARY_LENGTH, 0, TEMPORARY_ALPHABET.length())
                .mapToObj(index -> String.valueOf(TEMPORARY_ALPHABET.charAt(index)))
                .collect(Collectors.joining());
        user.setPasswordHash(passwordEncoder.encode(temporaryPassword));
        user.setMustChangePassword(true);
        appUserRepository.save(user);

        tokenRevocationService.revoke(user.getUsername());
        refreshTokenService.revokeAll(user.getUsername());
        log.info("Password {} di-reset oleh {} (token dicabut)", user.getUsername(), actorUsername);
        return new TemporaryPasswordResponse(user.getUsername(), temporaryPassword);
    }

    @Override
    public UserResponse changePassword(String username, String newPassword) {
        AppUser user = appUserRepository.findByUsername(normalizeUsername(username))
                .filter(AppUser::isEnabled)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Akun tidak tersedia"));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setMustChangePassword(false);
        AppUser saved = appUserRepository.save(user);

        tokenRevocationService.revokeIssuedBefore(saved.getUsername(), Instant.now());
        refreshTokenService.revokeAll(saved.getUsername());
        log.info("Password {} diganti oleh pemiliknya (sesi lama dicabut)", saved.getUsername());
        return toResponse(saved);
    }

    private UserResponse createInternal(String rawUsername, String rawPassword, String rawEmail,
                                        String fullName, Set<UserRole> roles) {
        String username = normalizeUsername(rawUsername);
        String email = normalizeEmail(rawEmail);

        // Username = pemilik dompet. Tanpa cek ini, user baru bisa menjadi pemilik dompet
        // yang sudah ada (mis. merchant) atau akun sistem.
        if (username.startsWith("system") || accountRepository.existsByOwnerId(username)
                || appUserRepository.existsByUsername(username)) {
            throw new DuplicateUserException("Username '" + username + "' sudah dipakai");
        }
        if (email != null && appUserRepository.existsByEmail(email)) {
            throw new DuplicateUserException("Email '" + email + "' sudah dipakai");
        }

        AppUser user = AppUser.builder()
                .username(username)
                .passwordHash(passwordEncoder.encode(rawPassword))
                .email(email)
                .fullName(fullName == null || fullName.isBlank() ? null : fullName.trim())
                .enabled(true)
                .roles(new java.util.HashSet<>(roles))
                .build();

        AppUser saved = appUserRepository.save(user);
        log.info("User '{}' dibuat dengan role {}", saved.getUsername(), saved.getRoles());
        return toResponse(saved);
    }

    private String normalizeUsername(String username) {
        return username == null ? null : username.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private UserResponse toResponse(AppUser user) {
        return UserResponse.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .enabled(user.isEnabled())
                .roles(user.getRoles().stream().map(Enum::name).sorted().toList())
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .build();
    }
}
