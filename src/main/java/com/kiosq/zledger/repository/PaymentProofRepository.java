package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.PaymentProof;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Repository metadata bukti bayar.
 */
public interface PaymentProofRepository extends JpaRepository<PaymentProof, UUID> {

    List<PaymentProof> findByTransactionIdOrderByCreatedAtAsc(UUID transactionId);

    boolean existsByTransactionIdAndChecksumSha256(UUID transactionId, String checksumSha256);

    List<PaymentProof> findByStatusAndCreatedAtBefore(
            com.kiosq.zledger.domain.enums.PaymentProofStatus status, LocalDateTime cutoff);

    List<PaymentProof> findByStatusAndExpiresAtBefore(
            com.kiosq.zledger.domain.enums.PaymentProofStatus status, LocalDateTime cutoff);
}
