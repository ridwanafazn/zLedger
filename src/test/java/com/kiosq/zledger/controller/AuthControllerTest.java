package com.kiosq.zledger.controller;

import com.kiosq.zledger.dto.AuthLoginRequest;
import com.kiosq.zledger.infrastructure.exception.GlobalExceptionHandler;
import com.kiosq.zledger.infrastructure.security.JwtService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit test (MockMvc) untuk {@link AuthController}.
 */
@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private JwtService jwtService;

    @Mock
    private com.kiosq.zledger.infrastructure.security.RefreshTokenService refreshTokenService;

    @Mock
    private org.springframework.security.core.userdetails.UserDetailsService userDetailsService;

    @Mock
    private com.kiosq.zledger.service.UserService userService;

    @Mock
    private com.kiosq.zledger.infrastructure.security.LoginAttemptService loginAttempts;

    private AuthController authController;

    @BeforeEach
    void setUp() {
        authController = new AuthController(authenticationManager, jwtService, refreshTokenService,
                userDetailsService, userService, loginAttempts);
        mockMvc = MockMvcBuilders.standaloneSetup(authController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("Registrasi valid harus 201 dan mengembalikan profil tanpa password")
    void register_shouldReturn201() throws Exception {
        when(userService.register(any())).thenReturn(
                com.kiosq.zledger.dto.UserResponse.builder()
                        .id(java.util.UUID.randomUUID())
                        .username("budi")
                        .email("budi@example.com")
                        .fullName("Budi")
                        .enabled(true)
                        .roles(List.of("CUSTOMER"))
                        .build());

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "budi",
                                  "password": "rahasia123",
                                  "email": "budi@example.com",
                                  "fullName": "Budi"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value("budi"))
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    @DisplayName("Registrasi dengan username terlalu pendek harus 400")
    void register_invalidUsername_shouldReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ab\",\"password\":\"rahasia123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    @DisplayName("/me harus mengembalikan profil dari database")
    void me_shouldReturnProfile() throws Exception {
        when(userService.getByUsername("customer")).thenReturn(
                com.kiosq.zledger.dto.UserResponse.builder()
                        .username("customer")
                        .fullName("Customer Demo")
                        .enabled(true)
                        .roles(List.of("CUSTOMER"))
                        .build());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/auth/me")
                        .principal(new UsernamePasswordAuthenticationToken(
                                "customer", null,
                                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("customer"))
                .andExpect(jsonPath("$.fullName").value("Customer Demo"));
    }

    @Test
    @DisplayName("Login valid harus mengembalikan access token dan refresh token")
    void login_shouldReturnToken() throws Exception {
        var authentication = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        when(authenticationManager.authenticate(any())).thenReturn(authentication);
        when(jwtService.generateToken("admin", List.of("ADMIN"), false)).thenReturn("jwt-token");
        when(jwtService.expirySeconds()).thenReturn(3600L);
        when(refreshTokenService.issue("admin")).thenReturn("refresh-token");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                AuthLoginRequest.builder().username("admin").password("admin123").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-token"))
                .andExpect(jsonPath("$.refreshToken").value("refresh-token"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.roles[0]").value("ADMIN"));
    }

    @Test
    @DisplayName("Login salah harus mengembalikan 401 problem+json")
    void login_badCredentials_shouldReturn401() throws Exception {
        when(authenticationManager.authenticate(any()))
                .thenThrow(new BadCredentialsException("bad credentials"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                AuthLoginRequest.builder().username("admin").password("salah").build())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("Login tanpa field wajib harus 400")
    void login_invalidBody_shouldReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    @DisplayName("Login dengan JSON rusak harus 400, bukan 500")
    void login_malformedJson_shouldReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{username:admin}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("Refresh token valid harus mengembalikan token baru (rotasi)")
    void refresh_shouldReturnNewTokens() throws Exception {
        var user = org.springframework.security.core.userdetails.User
                .withUsername("customer")
                .password("x")
                .roles("CUSTOMER")
                .build();

        when(refreshTokenService.consume("refresh-1")).thenReturn("customer");
        when(userDetailsService.loadUserByUsername("customer")).thenReturn(user);
        when(jwtService.generateToken("customer", List.of("CUSTOMER"), false)).thenReturn("jwt-new");
        when(jwtService.expirySeconds()).thenReturn(3600L);
        when(refreshTokenService.issue("customer")).thenReturn("refresh-2");

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                com.kiosq.zledger.dto.RefreshTokenRequest.builder()
                                        .refreshToken("refresh-1").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-new"))
                .andExpect(jsonPath("$.refreshToken").value("refresh-2"));
    }

    @Test
    @DisplayName("Refresh token tidak valid harus 401")
    void refresh_invalidToken_shouldReturn401() throws Exception {
        when(refreshTokenService.consume("refresh-lama"))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.UNAUTHORIZED, "Refresh token tidak valid atau kedaluwarsa"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"refresh-lama\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    @DisplayName("Database mati saat refresh: 503 dan refresh token tetap bisa dipakai")
    void refresh_databaseDown_shouldKeepToken() throws Exception {
        when(refreshTokenService.consume("refresh-1")).thenReturn("customer");
        when(userDetailsService.loadUserByUsername("customer"))
                .thenThrow(new org.springframework.transaction.CannotCreateTransactionException("mati"));

        mockMvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"refresh-1\"}"))
                .andExpect(status().isServiceUnavailable());
        org.mockito.Mockito.verify(refreshTokenService).restore("refresh-1", "customer");
    }

    @Test
    @DisplayName("Database mati saat login: 503, bukan password salah, dan tidak dihitung sebagai kegagalan")
    void login_databaseDown_shouldReturn503() throws Exception {
        when(authenticationManager.authenticate(any())).thenThrow(
                new org.springframework.security.authentication.InternalAuthenticationServiceException("mati",
                        new org.springframework.transaction.CannotCreateTransactionException("mati")));

        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"customer\",\"password\":\"rahasia123\"}"))
                .andExpect(status().isServiceUnavailable());
        org.mockito.Mockito.verify(loginAttempts, org.mockito.Mockito.never()).failed(any(), any());
    }

    @Test
    @DisplayName("Logout harus mencabut refresh token (204)")
    void logout_shouldRevokeToken() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"refresh-1\"}"))
                .andExpect(status().isNoContent());

        org.mockito.Mockito.verify(refreshTokenService).revoke("refresh-1");
    }
}
