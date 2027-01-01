package com.kiosq.zledger.service.impl;

import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.security.access.AccessDeniedException;
import com.kiosq.zledger.infrastructure.security.LocationAccess;
import com.kiosq.zledger.repository.UserRoleLocationRepository;
import com.kiosq.zledger.repository.LocationRepository;
import com.kiosq.zledger.dto.UserRolesRequest;
import com.kiosq.zledger.dto.LocationResponse;
import com.kiosq.zledger.domain.entities.UserRoleLocation;
import com.kiosq.zledger.domain.entities.Location;
import java.util.TreeMap;
import java.util.EnumMap;
import java.util.Map;
import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.entities.AppUser;
import com.kiosq.zledger.domain.enums.AccountType;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.PageResponse;
import com.kiosq.zledger.dto.RegisterRequest;
import com.kiosq.zledger.dto.TemporaryPasswordResponse;
import com.kiosq.zledger.dto.UserCreateRequest;
import com.kiosq.zledger.dto.UserResponse;
import com.kiosq.zledger.infrastructure.DuplicateUserException;
import com.kiosq.zledger.infrastructure.Idempotent;
import com.kiosq.zledger.infrastructure.config.RegistrationProperties;
import com.kiosq.zledger.infrastructure.security.RefreshTokenService;
import com.kiosq.zledger.infrastructure.security.TokenRevocationService;
import com.kiosq.zledger.repository.AccountRepository;
import com.kiosq.zledger.repository.AppUserRepository;
import com.kiosq.zledger.service.UserService;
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
    private final LocationRepository locationRepository;
    private final UserRoleLocationRepository userRoleLocationRepository;
    private final LocationAccess locationAccess;
    @Override
    @Transactional
    public UserResponse register(RegisterRequest request) {
        UserResponse user = createInternal(request.getUsername(), request.getPassword(), request.getEmail(),
                request.getFullName(), Set.of(UserRole.CUSTOMER), Map.of());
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
        Map<UserRole, Set<UUID>> locations = validLocations(request.getRoles(), request.getLocations());
        UserResponse user = createInternal(request.getUsername(), request.getPassword(), request.getEmail(),
                request.getFullName(), request.getRoles(), locations);
        if (request.getRoles().stream().anyMatch(UserRole::shops)) {
            openMissingWallets(user.getUsername());
        }
        return user;
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getById(UUID userId) {
        return withLocations(appUserRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + userId)));
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getByUsername(String username) {
        return withLocations(appUserRepository.findByUsername(normalizeUsername(username))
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
                .content(withLocations(users.getContent()))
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

        return withLocations(saved);
    }

    @Override
    @Transactional
    public UserResponse updateRoles(UUID userId, UserRolesRequest request, String actorUsername) {
        AppUser user = appUserRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("User tidak ditemukan: " + userId));
        if (user.getUsername().equals(normalizeUsername(actorUsername))) {
            // Mencegah admin terakhir mengunci dirinya sendiri.
            throw new IllegalArgumentException("Tidak dapat mengubah role akun sendiri");
        }
        Map<UserRole, Set<UUID>> locations = validLocations(request.roles(), request.locations());

        userRoleLocationRepository.deleteByUserId(userId);
        user.getRoles().clear();
        user.getRoles().addAll(request.roles());
        AppUser saved = appUserRepository.saveAndFlush(user);
        assignLocations(userId, locations);
        if (request.roles().stream().anyMatch(UserRole::shops)) {
            openMissingWallets(saved.getUsername());
        }

        // Setelah commit: refresh di antaranya akan menerbitkan token baru dengan role lama.
        // Refresh token dibiarkan, jadi pengguna tidak perlu masuk ulang.
        afterCommit(() -> {
            locationAccess.evict(saved.getUsername());
            tokenRevocationService.revokeIssuedBefore(saved.getUsername(), Instant.now());
        });
        log.info("Role {} diganti menjadi {} oleh {}", saved.getUsername(), request.roles(), actorUsername);
        return withLocations(saved);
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

        if (user.isReadOnly()) {
            throw new AccessDeniedException("Password akun demo ini tidak bisa diganti");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setMustChangePassword(false);
        AppUser saved = appUserRepository.save(user);

        tokenRevocationService.revokeIssuedBefore(saved.getUsername(), Instant.now());
        refreshTokenService.revokeAll(saved.getUsername());
        log.info("Password {} diganti oleh pemiliknya (sesi lama dicabut)", saved.getUsername());
        return withLocations(saved);
    }

    private UserResponse createInternal(String rawUsername, String rawPassword, String rawEmail,
                                        String fullName, Set<UserRole> roles,
                                        Map<UserRole, Set<UUID>> locations) {
        String username = normalizeUsername(rawUsername);
        String email = normalizeEmail(rawEmail);

        // Username = pemilik dompet. Tanpa cek ini, user baru bisa menjadi pemilik dompet
        // yang sudah ada (mis. merchant), akun sistem, atau akun toko yang akan dibuat (store-<kode>).
        if (username.startsWith("system") || username.startsWith("store-") || accountRepository.existsByOwnerId(username)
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

        AppUser saved = appUserRepository.saveAndFlush(user);
        assignLocations(saved.getId(), locations);
        log.info("User '{}' dibuat dengan role {}", saved.getUsername(), saved.getRoles());
        return withLocations(saved);
    }

    /** Memeriksa setiap role yang terikat lokasi punya lokasi aktif dengan jenis yang benar. */
    private Map<UserRole, Set<UUID>> validLocations(Set<UserRole> roles, Map<UserRole, Set<UUID>> requested) {
        if (roles.contains(UserRole.MERCHANT)) {
            throw new IllegalArgumentException("Role MERCHANT sudah diganti FRANCHISE_OWNER");
        }
        Map<UserRole, Set<UUID>> locations = requested == null ? Map.of() : requested;
        for (UserRole role : locations.keySet()) {
            if (role.locationType() == null || !roles.contains(role)) {
                throw new IllegalArgumentException("Role " + role + " tidak memakai lokasi atau tidak dipilih");
            }
        }
        Map<UserRole, Set<UUID>> valid = new EnumMap<>(UserRole.class);
        for (UserRole role : roles) {
            if (role.locationType() == null) {
                continue;
            }
            Set<UUID> ids = locations.get(role);
            if (ids == null || ids.isEmpty()) {
                throw new IllegalArgumentException("Role " + role + " wajib punya minimal satu lokasi");
            }
            List<Location> found = locationRepository.findAllById(ids);
            boolean matches = found.size() == ids.size() && found.stream().allMatch(location ->
                    location.getType() == role.locationType()
                            && Location.ACTIVE.equals(location.getStatus())
                            && (role != UserRole.FRANCHISE_OWNER
                                || Location.FRANCHISE.equals(location.getOwnership())));
            if (!matches) {
                throw new IllegalArgumentException("Lokasi untuk role " + role + " tidak ditemukan atau tidak cocok");
            }
            valid.put(role, ids);
        }
        return valid;
    }

    private void assignLocations(UUID userId, Map<UserRole, Set<UUID>> locations) {
        List<UserRoleLocation> grants = new ArrayList<>();
        locations.forEach((role, ids) -> ids.forEach(id -> grants.add(new UserRoleLocation(userId, role, id))));
        userRoleLocationRepository.saveAllAndFlush(grants);
    }

    private static void afterCommit(Runnable work) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            work.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                work.run();
            }
        });
    }

    private UserResponse withLocations(AppUser user) {
        return withLocations(List.of(user)).getFirst();
    }

    /** Dua query untuk berapa pun jumlah pengguna. */
    private List<UserResponse> withLocations(List<AppUser> users) {
        List<UserRoleLocation> grants = userRoleLocationRepository.findByUserIdIn(
                users.stream().map(AppUser::getId).toList());
        Map<UUID, LocationResponse> locations = grants.isEmpty() ? Map.of() : locationRepository.findAllById(
                        grants.stream().map(UserRoleLocation::getLocationId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Location::getId, LocationResponse::of));
        return users.stream().map(user -> {
            Map<String, List<LocationResponse>> byRole = new TreeMap<>();
            grants.stream().filter(grant -> grant.getUserId().equals(user.getId()))
                    .forEach(grant -> byRole.computeIfAbsent(grant.getRole().name(), role -> new ArrayList<>())
                            .add(locations.get(grant.getLocationId())));
            UserResponse response = toResponse(user);
            response.setLocations(byRole);
            return response;
        }).toList();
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
                .readOnly(user.isReadOnly())
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .build();
    }
}
