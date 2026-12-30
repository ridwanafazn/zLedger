package com.kiosq.zledger.dto;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response login berisi JWT dan role pengguna.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthLoginResponse {

    private String accessToken;
    private String tokenType;
    private long expiresInSeconds;
    private String refreshToken;
    private String username;
    private List<String> roles;

    /** Akun demo yang hanya bisa melihat. */
    private boolean readOnly;
}
