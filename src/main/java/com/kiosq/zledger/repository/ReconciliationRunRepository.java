package com.kiosq.zledger.repository;

import com.kiosq.zledger.domain.entities.ReconciliationRun;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Repository riwayat eksekusi rekonsiliasi.
 */
public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRun, UUID> {
}
