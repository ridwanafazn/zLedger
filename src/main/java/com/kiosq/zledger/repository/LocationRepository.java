package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.Location;
import com.kiosq.zledger.domain.enums.LocationType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository untuk {@link Location}.
 */
public interface LocationRepository extends JpaRepository<Location, UUID> {

    boolean existsByLedgerOwnerIdAndStatus(String ledgerOwnerId, String status);

    boolean existsByIdAndStatus(UUID id, String status);

    Optional<Location> findByLedgerOwnerId(String ledgerOwnerId);

    Optional<Location> findByCode(String code);

    @Query("""
            select l from Location l
             where l.status = 'ACTIVE'
               and (:type is null or l.type = :type)
               and (:city is null or lower(l.city) = lower(cast(:city as string)))
             order by l.name, l.code
            """)
    List<Location> findActive(@Param("type") LocationType type, @Param("city") String city);

    /** @param like potongan nama, kode, atau kota dengan huruf kecil; @param exact penerima pembayaran, persis */
    @Query("""
            select l from Location l
             where (:type is null or l.type = :type)
               and (:status is null or l.status = :status)
               and (lower(l.name) like :like escape '\\' or l.code like :like escape '\\'
                    or lower(l.city) like :like escape '\\' or l.ledgerOwnerId = :exact)
             order by l.name, l.code
            """)
    Page<Location> search(@Param("type") LocationType type, @Param("status") String status,
                          @Param("like") String like, @Param("exact") String exact, Pageable pageable);
}
