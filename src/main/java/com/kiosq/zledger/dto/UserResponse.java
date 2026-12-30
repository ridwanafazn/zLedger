package com.kiosq.zledger.dto;

import java.util.Map;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Representasi user untuk API. Tidak pernah memuat hash password.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserResponse {

    private UUID id;
    private String username;
    private String email;
    private String fullName;
    private boolean enabled;
    private List<String> roles;
    /** Lokasi per role, hanya untuk role yang terikat lokasi. */
    private Map<String, List<LocationResponse>> locations;
    private boolean readOnly;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
