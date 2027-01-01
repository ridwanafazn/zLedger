package com.kiosq.zledger.infrastructure.exception;

import org.hibernate.TransactionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.context.request.ServletWebRequest;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void unreachableDatabaseAsksTheCallerToRetry() {
        assertEquals(503, status(new DataAccessResourceFailureException("putus")));
        assertEquals(503, status(new CannotCreateTransactionException("tidak ada koneksi")));
        assertEquals(503, status(new IllegalStateException(new SQLException("berhenti", "57P02"))));
        assertEquals(503, status(new JpaSystemException(new TransactionException("gagal rollback"))));
    }

    @Test
    void otherFailuresStayInternal() {
        assertEquals(500, status(new IllegalStateException("cacat")));
        assertEquals(500, status(new IllegalStateException(new SQLException("sintaks", "42601"))));
    }

    private int status(Exception ex) {
        return handler.handleGeneric(ex, new ServletWebRequest(new MockHttpServletRequest())).getStatusCode().value();
    }
}
