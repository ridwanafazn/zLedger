package com.alfagift.finledger.controller;

import com.alfagift.finledger.dto.AuthLoginRequest;
import com.alfagift.finledger.dto.AuthLoginResponse;
import com.alfagift.finledger.dto.ChangePasswordRequest;
import com.alfagift.finledger.dto.RefreshTokenRequest;
import com.alfagift.finledger.dto.RegisterRequest;
import com.alfagift.finledger.dto.UserResponse;
import com.alfagift.finledger.infrastructure.PasswordChangeRequiredException;
import com.alfagift.finledger.infrastructure.security.JwtService;
import com.alfagift.finledger.infrastructure.security.RefreshTokenService;
import com.alfagift.finledger.service.UserService;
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

    @PostMapping("/register")
    @Operation(summary = "Registrasi pengguna baru",
            description = "Membuat akun CUSTOMER beserta dompet IDR dan A_POIN. Role tidak dapat dipilih klien; " +
                    "akun MERCHANT/ADMIN hanya dibuat lewat endpoint admin.")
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
            @ApiResponse(responseCode = "403",
                    description = "PASSWORD_CHANGE_REQUIRED: password sementara benar, tetapi harus diganti dulu")
    })
    public ResponseEntity<AuthLoginResponse> login(@Valid @RequestBody AuthLoginRequest request) {
        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));

            List<String> roles = rolesOf(authentication);
            String accessToken = jwtService.generateToken(authentication.getName(), roles);
            String refreshToken = refreshTokenService.issue(authentication.getName());

            return ResponseEntity.ok(buildResponse(authentication.getName(), roles, accessToken, refreshToken));
        } catch (CredentialsExpiredException ex) {
            // Spring memeriksa ini setelah passwordnya cocok, jadi password yang salah tetap 401.
            throw new PasswordChangeRequiredException();
        } catch (AuthenticationException ex) {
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
    public ResponseEntity<AuthLoginResponse> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        try {
            authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(
                    request.username(), request.currentPassword()));
        } catch (CredentialsExpiredException ex) {
            // Password sementaranya cocok; memang untuk diganti di sini.
        } catch (AuthenticationException ex) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Username atau password salah");
        }
        if (request.newPassword().equals(request.currentPassword())) {
            throw new IllegalArgumentException("Password baru harus berbeda dari password sekarang");
        }

        UserResponse user = userService.changePassword(request.username(), request.newPassword());
        String accessToken = jwtService.generateToken(user.getUsername(), user.getRoles());
        String refreshToken = refreshTokenService.issue(user.getUsername());
        return ResponseEntity.ok(buildResponse(user.getUsername(), user.getRoles(), accessToken, refreshToken));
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
        }

        if (!user.isEnabled()) {
            refreshTokenService.revokeAll(username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Akun dinonaktifkan");
        }

        if (!user.isCredentialsNonExpired()) {
            refreshTokenService.revokeAll(username);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Password harus diganti dulu");
        }

        List<String> roles = user.getAuthorities().stream()
                .map(authority -> authority.getAuthority().replace("ROLE_", ""))
                .toList();

        String accessToken = jwtService.generateToken(username, roles);
        String newRefreshToken = refreshTokenService.issue(username);

        return ResponseEntity.ok(buildResponse(username, roles, accessToken, newRefreshToken));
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

    private List<String> rolesOf(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority().replace("ROLE_", ""))
                .toList();
    }

    private AuthLoginResponse buildResponse(String username, List<String> roles,
                                            String accessToken, String refreshToken) {
        return AuthLoginResponse.builder()
                .accessToken(accessToken)
                .tokenType("Bearer")
                .expiresInSeconds(jwtService.expirySeconds())
                .refreshToken(refreshToken)
                .username(username)
                .roles(roles)
                .build();
    }
}
