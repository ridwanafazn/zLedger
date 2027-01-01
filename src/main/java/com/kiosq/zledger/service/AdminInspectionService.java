package com.kiosq.zledger.service;

import com.kiosq.zledger.dto.IdempotencyInspectionResponse;
import com.kiosq.zledger.dto.OutboxEventResponse;
import com.kiosq.zledger.dto.OutboxSummaryResponse;
import com.kiosq.zledger.dto.PageResponse;

/**
 * Inspeksi read-only untuk kebutuhan demo dan audit.
 */
public interface AdminInspectionService {

    PageResponse<OutboxEventResponse> listOutbox(String status, int page, int size);

    OutboxSummaryResponse outboxSummary();

    IdempotencyInspectionResponse inspectIdempotency(String key);
}
