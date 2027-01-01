package com.kiosq.zledger.domain.entities;

import com.kiosq.zledger.domain.enums.UserRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

/**
 * Tempat berlakunya satu role seorang pengguna, mis. STORE_STAFF di toko-001.
 */
@Entity
@Table(name = "user_role_locations")
@IdClass(UserRoleLocation.Key.class)
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class UserRoleLocation {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 32)
    private UserRole role;

    @Id
    @Column(name = "location_id")
    private UUID locationId;

    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private UUID userId;
        private UserRole role;
        private UUID locationId;
    }
}
