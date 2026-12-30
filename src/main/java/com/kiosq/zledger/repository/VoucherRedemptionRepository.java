package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.VoucherRedemption;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/**
 * Repository riwayat redeem voucher.
 */
public interface VoucherRedemptionRepository extends JpaRepository<VoucherRedemption, UUID> {

    boolean existsByVoucherIdAndOwnerId(UUID voucherId, String ownerId);

    /**
     * Mengunci penukaran dan memeriksa apakah voucher-nya sudah dipakai di pesanan. Kosong bila transaksi ini bukan
     * penukaran voucher.
     */
    @Query(value = """
            SELECT used_order_id IS NOT NULL FROM voucher_redemptions WHERE transaction_id = :transactionId FOR UPDATE
            """, nativeQuery = true)
    Optional<Boolean> lockAndCheckUsed(@Param("transactionId") UUID transactionId);

    Page<VoucherRedemption> findByOwnerId(String ownerId, Pageable pageable);
}
