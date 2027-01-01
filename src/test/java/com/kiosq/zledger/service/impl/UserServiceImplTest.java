package com.kiosq.zledger.service.impl;

import com.kiosq.zledger.domain.entities.Account;
import com.kiosq.zledger.domain.entities.AppUser;
import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.enums.UserRole;
import com.kiosq.zledger.dto.RegisterRequest;
import com.kiosq.zledger.dto.UserCreateRequest;
import com.kiosq.zledger.infrastructure.DuplicateUserException;
import com.kiosq.zledger.infrastructure.config.RegistrationProperties;
import com.kiosq.zledger.infrastructure.security.RefreshTokenService;
import com.kiosq.zledger.infrastructure.security.TokenRevocationService;
import com.kiosq.zledger.repository.AppUserRepository;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit test untuk {@link UserServiceImpl}.
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    private static final UUID USER_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");

    @Mock
    private AppUserRepository appUserRepository;

    @Mock
    private com.kiosq.zledger.repository.AccountRepository accountRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private RefreshTokenService refreshTokenService;

    @Mock
    private TokenRevocationService tokenRevocationService;

    @Mock
    private com.kiosq.zledger.repository.LocationRepository locationRepository;

    @Mock
    private com.kiosq.zledger.repository.UserRoleLocationRepository userRoleLocationRepository;

    @Mock
    private com.kiosq.zledger.infrastructure.security.LocationAccess locationAccess;

    @Spy
    private RegistrationProperties registrationProperties =
            new RegistrationProperties(new BigDecimal("500000"), new BigDecimal("1000"));

    @InjectMocks
    private UserServiceImpl userService;

    @Nested
    @DisplayName("register")
    class Register {

        @BeforeEach
        void setUpEncoder() {
            org.mockito.Mockito.lenient().when(passwordEncoder.encode(anyString())).thenReturn("$2a$10$hashed");
            org.mockito.Mockito.lenient().when(appUserRepository.saveAndFlush(any(AppUser.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));
        }

        @Test
        @DisplayName("Username yang sudah menjadi pemilik dompet atau akun sistem tidak bisa didaftarkan")
        void shouldRejectUsernameOwningWallet() {
            when(accountRepository.existsByOwnerId("merch-001")).thenReturn(true);

            for (String username : new String[]{"Merch-001", "system", "system-settlement", "store-toko-002"}) {
                assertThatThrownBy(() -> userService.register(RegisterRequest.builder()
                        .username(username).password("rahasia123").build()))
                        .isInstanceOf(DuplicateUserException.class);
            }
            verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        }

        @Test
        @DisplayName("Registrasi publik selalu membuat CUSTOMER dan menormalisasi username/email")
        void shouldCreateCustomerWithNormalizedIdentity() {
            RegisterRequest request = RegisterRequest.builder()
                    .username("  Budi.Santoso ")
                    .password("rahasia123")
                    .email("  Budi@Example.COM ")
                    .fullName("Budi Santoso")
                    .build();

            var response = userService.register(request);

            assertThat(response.getUsername()).isEqualTo("budi.santoso");
            assertThat(response.getEmail()).isEqualTo("budi@example.com");
            assertThat(response.getRoles()).containsExactly("CUSTOMER");
            assertThat(response.isEnabled()).isTrue();

            ArgumentCaptor<AppUser> captor = ArgumentCaptor.forClass(AppUser.class);
            verify(appUserRepository).saveAndFlush(captor.capture());
            assertThat(captor.getValue().getPasswordHash()).isEqualTo("$2a$10$hashed");
            assertThat(captor.getValue().getRoles()).containsExactly(UserRole.CUSTOMER);

            ArgumentCaptor<Account> wallets = ArgumentCaptor.forClass(Account.class);
            verify(accountRepository, times(2)).save(wallets.capture());
            assertThat(wallets.getAllValues())
                    .extracting(Account::getOwnerId, Account::getCurrency, Account::getBalance,
                            Account::getOpeningBalance)
                    .containsExactly(
                            tuple("budi.santoso", Currency.IDR, new BigDecimal("500000"), new BigDecimal("500000")),
                            tuple("budi.santoso", Currency.A_POIN, new BigDecimal("1000"), new BigDecimal("1000")));
        }

        @Test
        @DisplayName("Username duplikat harus 409 tanpa menyimpan apa pun")
        void duplicateUsername_shouldBeRejected() {
            when(appUserRepository.existsByUsername("budi")).thenReturn(true);

            RegisterRequest request = RegisterRequest.builder()
                    .username("budi")
                    .password("rahasia123")
                    .build();

            assertThatThrownBy(() -> userService.register(request))
                    .isInstanceOf(DuplicateUserException.class)
                    .hasMessageContaining("Username");

            verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        }

        @Test
        @DisplayName("Email duplikat harus 409")
        void duplicateEmail_shouldBeRejected() {
            when(appUserRepository.existsByUsername("budi")).thenReturn(false);
            when(appUserRepository.existsByEmail("budi@example.com")).thenReturn(true);

            RegisterRequest request = RegisterRequest.builder()
                    .username("budi")
                    .password("rahasia123")
                    .email("budi@example.com")
                    .build();

            assertThatThrownBy(() -> userService.register(request))
                    .isInstanceOf(DuplicateUserException.class)
                    .hasMessageContaining("Email");

            verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        }

        @Test
        @DisplayName("Email kosong disimpan sebagai null, bukan string kosong")
        void blankEmail_shouldBeStoredAsNull() {
            RegisterRequest request = RegisterRequest.builder()
                    .username("budi")
                    .password("rahasia123")
                    .email("   ")
                    .build();

            var response = userService.register(request);

            assertThat(response.getEmail()).isNull();
            verify(appUserRepository, never()).existsByEmail(anyString());
        }
    }

    @Nested
    @DisplayName("create (admin)")
    class CreateByAdmin {

        @BeforeEach
        void setUpEncoder() {
            org.mockito.Mockito.lenient().when(passwordEncoder.encode(anyString())).thenReturn("$2a$10$hashed");
            org.mockito.Mockito.lenient().when(appUserRepository.saveAndFlush(any(AppUser.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));
        }

        @Test
        @DisplayName("Admin dapat membuat user dengan banyak role")
        void shouldCreateUserWithGivenRoles() {
            UserCreateRequest request = UserCreateRequest.builder()
                    .username("merchant.baru")
                    .password("rahasia123")
                    .roles(Set.of(UserRole.PROCUREMENT, UserRole.CUSTOMER))
                    .build();

            var response = userService.create(request, "idem-1");

            assertThat(response.getRoles()).containsExactly("CUSTOMER", "PROCUREMENT");
            verify(accountRepository, times(2)).save(any(Account.class));
        }

        @Test
        @DisplayName("Admin baru tidak mendapat dompet")
        void adminGetsNoWallet() {
            userService.create(UserCreateRequest.builder()
                    .username("admin.dua").password("rahasia123").roles(Set.of(UserRole.ADMIN)).build(), "idem-2");

            verify(accountRepository, never()).save(any(Account.class));
        }

        @Test
        @DisplayName("Admin tidak bisa membuat user yang mengambil alih dompet toko atau akun sistem")
        void shouldRejectUsernameOwningWallet() {
            when(accountRepository.existsByOwnerId("merch-001")).thenReturn(true);

            for (String username : new String[]{"merch-001", "system-fee"}) {
                assertThatThrownBy(() -> userService.create(UserCreateRequest.builder()
                        .username(username).password("rahasia123").roles(Set.of(UserRole.CUSTOMER)).build(), "idem-3"))
                        .isInstanceOf(DuplicateUserException.class);
            }
            verify(appUserRepository, never()).saveAndFlush(any(AppUser.class));
        }
    }

    @Nested
    @DisplayName("updateStatus")
    class UpdateStatus {

        private AppUser user;

        @BeforeEach
        void setUpUser() {
            user = AppUser.builder()
                    .id(USER_ID)
                    .username("budi")
                    .passwordHash("hash")
                    .enabled(true)
                    .roles(Set.of(UserRole.CUSTOMER))
                    .build();
            when(appUserRepository.findById(USER_ID)).thenReturn(Optional.of(user));
            org.mockito.Mockito.lenient().when(appUserRepository.save(any(AppUser.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));
        }

        @Test
        @DisplayName("Menonaktifkan user harus mencabut refresh token dan access token")
        void disable_shouldRevokeAllTokens() {
            var response = userService.updateStatus(USER_ID, false, "admin");

            assertThat(response.isEnabled()).isFalse();
            verify(refreshTokenService).revokeAll("budi");
            verify(tokenRevocationService).revoke("budi");
        }

        @Test
        @DisplayName("Mengaktifkan user hanya mencabut token lama")
        void enable_shouldRevokeOldTokensOnly() {
            user.setEnabled(false);

            var response = userService.updateStatus(USER_ID, true, "admin");

            assertThat(response.isEnabled()).isTrue();
            verify(tokenRevocationService).revokeIssuedBefore(org.mockito.ArgumentMatchers.eq("budi"), any());
            verify(tokenRevocationService, never()).revoke(anyString());
            verify(refreshTokenService, never()).revokeAll(anyString());
        }

        @Test
        @DisplayName("Admin tidak boleh menonaktifkan akunnya sendiri")
        void selfDisable_shouldBeRejected() {
            assertThatThrownBy(() -> userService.updateStatus(USER_ID, false, "BUDI"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("sendiri");
        }

        @Test
        @DisplayName("Reset password memakai password acak, mencabut sesi, dan tidak berlaku untuk akun sendiri")
        void resetPassword() {
            when(passwordEncoder.encode(anyString())).thenReturn("hash-baru");

            var first = userService.resetPassword(USER_ID, "admin");
            var second = userService.resetPassword(USER_ID, "admin");

            assertThat(first.temporaryPassword()).matches("[a-z2-9]{12}").isNotEqualTo(second.temporaryPassword());
            assertThat(first.toString()).doesNotContain(first.temporaryPassword());
            assertThat(user.isMustChangePassword()).isTrue();
            assertThat(user.getPasswordHash()).isEqualTo("hash-baru");
            verify(tokenRevocationService, times(2)).revoke("budi");
            verify(refreshTokenService, times(2)).revokeAll("budi");

            assertThatThrownBy(() -> userService.resetPassword(USER_ID, "BUDI"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("User tidak ditemukan harus 404")
        void missingUser_shouldThrow() {
            when(appUserRepository.findById(USER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.updateStatus(USER_ID, false, "admin"))
                    .isInstanceOf(EntityNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("search")
    class Search {

        @Test
        @DisplayName("Pagination dan mapping role harus benar")
        void shouldMapPage() {
            AppUser user = AppUser.builder()
                    .id(USER_ID)
                    .username("budi")
                    .enabled(true)
                    .roles(Set.of(UserRole.CUSTOMER, UserRole.ADMIN))
                    .build();

            when(appUserRepository.findAll(any(Specification.class), any(PageRequest.class)))
                    .thenReturn(new PageImpl<>(List.of(user), PageRequest.of(0, 20), 1));

            var response = userService.search(null, null, null, 0, 20);

            assertThat(response.getContent()).hasSize(1);
            assertThat(response.getContent().get(0).getRoles()).containsExactly("ADMIN", "CUSTOMER");
            assertThat(response.getPage().getTotalElements()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("read")
    class Read {

        @Test
        @DisplayName("getByUsername menormalisasi input")
        void shouldNormalizeUsername() {
            AppUser user = AppUser.builder().username("budi").roles(Set.of(UserRole.CUSTOMER)).build();
            when(appUserRepository.findByUsername("budi")).thenReturn(Optional.of(user));

            var response = userService.getByUsername(" BUDI ");

            assertThat(response.getUsername()).isEqualTo("budi");
        }

        @Test
        @DisplayName("getById tidak ditemukan harus 404")
        void missingId_shouldThrow() {
            when(appUserRepository.findById(USER_ID)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.getById(USER_ID))
                    .isInstanceOf(EntityNotFoundException.class);
        }
    }
}
