package com.kiosq.zledger.infrastructure.security;

import com.kiosq.zledger.domain.entities.AppUser;
import com.kiosq.zledger.domain.entities.UserRoleLocation;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.repository.AppUserRepository;
import com.kiosq.zledger.repository.LocationRepository;
import com.kiosq.zledger.repository.UserRoleLocationRepository;
import com.kiosq.zledger.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Membuat akun dari konfigurasi bila belum ada. Password dan role akun yang sudah ada tidak
 * ditimpa; hanya status hanya-baca yang selalu mengikuti konfigurasi.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class UserBootstrap implements ApplicationRunner {

    private final AppUserRepository appUserRepository;
    private final LocationRepository locationRepository;
    private final UserRoleLocationRepository userRoleLocationRepository;
    private final SecurityUsersProperties securityUsersProperties;
    private final PasswordEncoder passwordEncoder;
    private final UserService userService;
    private final TokenRevocationService tokenRevocationService;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (securityUsersProperties.users() == null) {
            return;
        }
        for (SecurityUsersProperties.User seed : securityUsersProperties.users()) {
            // Admin pemilik bersifat opsional: tanpa password di environment, akunnya tidak dibuat.
            if (seed.password() == null || seed.password().isBlank()) {
                continue;
            }
            String username = seed.username().trim().toLowerCase(Locale.ROOT);
            Set<UserRole> roles = seed.roles().stream()
                    .map(role -> UserRole.valueOf(role.trim().toUpperCase(Locale.ROOT)))
                    .collect(Collectors.toSet());
            if (roles.stream().anyMatch(UserRole::shops)) {
                userService.openMissingWallets(username);
            }
            Optional<AppUser> existing = appUserRepository.findByUsername(username);
            if (existing.isPresent()) {
                sync(existing.get(), seed, roles);
            } else {
                create(username, seed, roles);
            }
        }
    }

    private void sync(AppUser user, SecurityUsersProperties.User seed, Set<UserRole> roles) {
        if (roles.contains(UserRole.ADMIN) && !user.getRoles().contains(UserRole.ADMIN)) {
            // Username itu sudah didaftarkan orang lain. Jangan diam-diam memberinya hak admin.
            log.error("Akun '{}' di konfigurasi seharusnya ADMIN, tetapi sudah dipakai akun lain. "
                    + "Pakai username lain.", user.getUsername());
            return;
        }
        if (user.isReadOnly() != seed.readOnly()) {
            user.setReadOnly(seed.readOnly());
            appUserRepository.save(user);
            // Token lama belum membawa tanda hanya-baca.
            tokenRevocationService.revokeIssuedBefore(user.getUsername(), Instant.now());
            log.info("Akun '{}' sekarang {}", user.getUsername(), seed.readOnly() ? "hanya baca" : "bisa mengubah");
        }
    }

    private void create(String username, SecurityUsersProperties.User seed, Set<UserRole> roles) {
        AppUser user = appUserRepository.saveAndFlush(AppUser.builder()
                .username(username)
                .passwordHash(passwordEncoder.encode(seed.password()))
                .fullName(seed.username())
                .enabled(true)
                .readOnly(seed.readOnly())
                .roles(roles)
                .build());
        Map<UserRole, List<String>> locations = seed.locations() == null ? Map.of() : seed.locations();
        locations.forEach((role, codes) -> codes.forEach(code -> userRoleLocationRepository.save(
                new UserRoleLocation(user.getId(), role, locationRepository.findByCode(code)
                        .orElseThrow(() -> new IllegalStateException("Lokasi seed tidak ada: " + code))
                        .getId()))));
        log.info("Seed user '{}' dibuat dengan role {}", username, roles);
    }
}
