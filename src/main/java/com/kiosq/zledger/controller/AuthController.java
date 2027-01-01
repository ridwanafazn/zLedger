package com.kiosq.zledger.controller;

import com.kiosq.zledger.infrastructure.security.LoginAttemptService;
import org.springframework.security.core.GrantedAuthority;
import java.util.Collection;
import jakarta.servlet.http.HttpServletRequest;
import com.kiosq.zledger.dto.AuthLoginRequest;
import com.kiosq.zledger.dto.AuthLoginResponse;
import com.kiosq.zledger.dto.ChangePasswordRequest;
import com.kiosq.zledger.dto.RefreshTokenRequest;
import com.kiosq.zledger.dto.RegisterRequest;
import com.kiosq.zledger.dto.UserResponse;
import com.kiosq.zledger.infrastructure.PasswordChangeRequiredException;
import com.kiosq.zledger.infrastructure.security.JwtService;
import com.kiosq.zledger.infrastructure.security.RefreshTokenService;
import com.kiosq.zledger.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Endpoint autentikasi: registrasi, login, refresh token, logout, ganti password, dan identitas pengguna.
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "Registrasi, login, refresh token, dan identitas pengguna")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final UserDetailsService userDetailsService;
    private final UserService userService;
    private final LoginAttemptService loginAttempts;
    @PostMapping("/register")
    @Operation(summary = "Registrasi pengguna baru",
            description = "Membuat akun CUSTOMER beserta dompet IDR dan A_POIN. Role tidak dapat dipilih klien; " +
                    "role lain hanya dibuat lewat endpoint admin.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Registrasi berhasil"),
            @ApiResponse(responseCode = "400", description = "Data tidak valid"),
            @ApiResponse(responseCode = "409", description = "Username/email sudah dipakai")
    })
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(userService.register(request));
    }

    @PostMapping("/login")
    @Operation(summary = "Login", description = "Menukar username/password dengan access token JWT dan refresh token.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Login berhasil"),
            @ApiResponse(responseCode = "401", description = "Kredensial salah atau akun nonaktif"),
            @ApiResponse(responseCode = "429", description = "10 kegagalan dalam 5 menit; lihat header Retry-After"),
            @ApiResponse(responseCode = "403",
                    description = "PASSWORD_CHANGE_REQUIRED: password sementara benar, tetapi harus diganti dulu")
    })
    public ResponseEntity<AuthLoginResponse> login(@Valid @RequestBody AuthLoginRequest request,
                                                   HttpServletRequest http) {
        String address = http.getRemoteAddr();
        loginAttempts.requireAllowed(request.getUsername(), address);
        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));
            loginAttempts.succeeded(request.getUsername(), address);
            boolean readOnly = isReadOnly(authentication.getAuthorities());

            List<String> roles = rolesOf(authentication.getAuthorities());
            String accessToken = jwtService.generateToken(authentication.getName(), roles, readOnly);
            String refreshToken = refreshTokenService.issue(authentication.getName());

            return ResponseEntity.ok(buildResponse(authentication.getName(), roles, readOnly, accessToken, refreshToken));
        } catch (CredentialsExpiredException ex) {
            // Spring memeriksa ini setelah passwordnya cocok, jadi password yang salah tetap 401.
            throw new PasswordChangeRequiredException();
        } catch (InternalAuthenticationServiceException ex) {
            // Database mati bukan password salah.
            throw ex;
        } catch (AuthenticationException ex) {
            loginAttempts.failed(request.getUsername(), address);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Username atau password salah");
        }
    }

    @PostMapping("/change-password")
    @Operation(summary = "Ganti password",
            description = "Memeriksa password sekarang (boleh password sementara dari admin), menyimpan yang baru, " +
                    "mencabut semua sesi lama, lalu mengembalikan sesi baru.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Password diganti"),
            @ApiResponse(responseCode = "400", description = "Password baru tidak valid atau sama dengan yang lama"),
            @ApiResponse(responseCode = "401", description = "Password sekarang salah atau akun nonaktif")
    })
    public ResponseEntity<AuthLoginResponse> changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                                            HttpServletRequest http) {
        String address = http.getRemoteAddr();
        loginAttempts.requireAllowed(request.username(), address);
        try {
            authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(
                    request.username(), request.currentPassword()));
        } catch (CredentialsExpiredException ex) {
            // Password sementaranya cocok; memang untuk diganti di sini.
        } catch (InternalAuthenticationServiceException ex) {
            throw ex;
        } catch (AuthenticationException ex) {
            loginAttempts.failed(request.username(), address);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Username atau password salah");
        }
        if (request.newPassword().equals(request.currentPassword())) {
            throw new IllegalArgumentException("Password baru harus berbeda dari password sekarang");
        }

        UserResponse user = userService.changePassword(request.username(), request.newPassword());
        String accessToken = jwtService.generateToken(user.getUsername(), user.getRoles(), user.isReadOnly());
        String refreshToken = refreshTokenService.issue(user.getUsername());
        return ResponseEntity.ok(buildResponse(user.getUsername(), user.getRoles(), user.isReadOnly(), accessToken, refreshToken));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh access token",
            description = "Menukar refresh token (sekali pakai) dengan access token + refresh token baru.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Token diperbarui"),
            @ApiResponse(responseCode = "401", description = "Refresh token tidak valid/kedaluwarsa/akun nonaktif")
    })
    public ResponseEntity<AuthLoginResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        String username = refreshTokenService.consume(request.getRefreshToken());

        UserDetails user;
        try {
            user = userDetailsService.loadUserByUsername(username);
        } catch (UsernameNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Akun tidak lagi tersedia");
        } catch (RuntimeException ex) {
            // Database mati: tanpa ini tokennya hangus dan pengguna harus masuk ulang.
            refreshTokenService.restore(request.getRefreshToken(), username);
            throw ex;
        }

        if (!user.isEnabled()) {
            refreshTokenService.revokeAll(username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Akun dinonaktifkan");
        }

        if (!user.isCredentialsNonExpired()) {
            refreshTokenService.revokeAll(username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Password harus diganti dulu");
        }

        List<String> roles = rolesOf(user.getAuthorities());
        boolean readOnly = isReadOnly(user.getAuthorities());
        String accessToken = jwtService.generateToken(username, roles, readOnly);
        String newRefreshToken = refreshTokenService.issue(username);

        return ResponseEntity.ok(buildResponse(username, roles, readOnly, accessToken, newRefreshToken));
    }

    @PostMapping("/logout")
    @Operation(summary = "Logout", description = "Mencabut refresh token aktif.")
    @ApiResponse(responseCode = "204", description = "Refresh token dicabut")
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        refreshTokenService.revoke(request.getRefreshToken());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    @Operation(summary = "Identitas saat ini",
            description = "Mengembalikan profil user (tanpa hash password) dari database.")
    public ResponseEntity<UserResponse> me(Authentication authentication) {
        return ResponseEntity.ok(userService.getByUsername(authentication.getName()));
    }

    private static List<String> rolesOf(Collection<? extends GrantedAuthority> authorities) {
        return authorities.stream()
                .map(GrantedAuthority::getAuthority)
                .filter(authority -> authority.startsWith("ROLE_"))
                .map(authority -> authority.substring("ROLE_".length()))
                .sorted()
                .toList();
    }

    private static boolean isReadOnly(Collection<? extends GrantedAuthority> authorities) {
        return authorities.stream().anyMatch(authority -> "READ_ONLY".equals(authority.getAuthority()));
    }

    private AuthLoginResponse buildResponse(String username, List<String> roles, boolean readOnly,
                                            String accessToken, String refreshToken) {
        return AuthLoginResponse.builder()
                .accessToken(accessToken)
                .tokenType("Bearer")
                .expiresInSeconds(jwtService.expirySeconds())
                .refreshToken(refreshToken)
                .username(username)
                .roles(roles)
                .readOnly(readOnly)
                .build();
    }
}
