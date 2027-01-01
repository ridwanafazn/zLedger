package com.kiosq.zledger.infrastructure.outbox;

import com.kiosq.zledger.domain.enums.Currency;
import com.kiosq.zledger.domain.events.PointsAwardedEvent;
import com.kiosq.zledger.infrastructure.tracing.TraceParent;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit test untuk {@link OutboxService}.
 */
@ExtendWith(MockitoExtension.class)
class OutboxServiceTest {

    @Mock
    private OutboxStore store;
    @Mock
    private TraceParent traceParent;

    @Test
    @DisplayName("enqueue menyimpan payload JSON bersama versi dan jejak permintaannya")
    void enqueue_shouldPersistPendingEvent() {
        OutboxService service = new OutboxService(store, new ObjectMapper(), traceParent);
        when(traceParent.current()).thenReturn("jejak");
        PointsAwardedEvent payload = PointsAwardedEvent.builder()
                .transactionId("tx-9")
                .ownerId("cust-001")
                .currency(Currency.A_POIN)
                .amount(new BigDecimal("1000"))
                .build();

        service.enqueue("topik-uji", "JOURNAL_TRANSACTION", "tx-9", "POINTS_AWARDED", payload);

        verify(store).insert(eq("topik-uji"), eq("JOURNAL_TRANSACTION"), eq("tx-9"), eq("POINTS_AWARDED"), eq(1),
                contains("\"transactionId\":\"tx-9\""), eq("jejak"));
    }
}
