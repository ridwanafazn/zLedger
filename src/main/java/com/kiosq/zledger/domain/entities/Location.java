package com.kiosq.zledger.domain.entities;

import com.kiosq.zledger.domain.enums.LocationType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * Toko atau pusat distribusi.
 */
@Entity
@Table(name = "locations")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Location {

    public static final String ACTIVE = "ACTIVE";
    public static final String FRANCHISE = "FRANCHISE";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @EqualsAndHashCode.Include
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", nullable = false, length = 32)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 16)
    private LocationType type;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    @Column(name = "city", nullable = false, length = 64)
    private String city;

    @Column(name = "address")
    private String address;

    /** OWNED (milik pusat) atau FRANCHISE. */
    @Column(name = "ownership", nullable = false, length = 16)
    @Builder.Default
    private String ownership = "OWNED";

    /** Pemilik akun ledger yang menerima pembayaran. Hanya diisi untuk toko. */
    @Column(name = "ledger_owner_id", length = 64)
    private String ledgerOwnerId;

    @Column(name = "status", nullable = false, length = 16)
    @Builder.Default
    private String status = ACTIVE;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;
}
