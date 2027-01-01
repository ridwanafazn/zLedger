package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.OutboxEvent;
import com.kiosq.zledger.domain.enums.OutboxStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Pembacaan outbox untuk halaman admin. Penulisannya lewat {@code OutboxStore}.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    Page<OutboxEvent> findByStatus(OutboxStatus status, Pageable pageable);

    long countByStatus(OutboxStatus status);
}
