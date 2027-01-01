package com.kiosq.zledger.remote;

import com.kiosq.zledger.catalog.CatalogItems;
import com.kiosq.zledger.infrastructure.exception.ApiErrorCodes;
import com.kiosq.zledger.infrastructure.exception.GlobalExceptionHandler.ProblemDetailResponse;
import com.kiosq.zledger.inventory.InsufficientStockException;
import com.kiosq.zledger.inventory.OrderStock;
import com.kiosq.zledger.service.CouponPort;
import com.kiosq.zledger.service.LocationPort;
import com.kiosq.zledger.service.OrderLedger;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Delegate;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Port modul yang dibuka untuk service lain di {@code /internal}. Hanya menerima token service, dan tidak diteruskan
 * gateway.
 * <p>
 * Setiap class hanya meneruskan ke isi modulnya; {@code @Fallback} membuat pemakai di dalam proses tetap mendapat yang
 * asli.
 */
final class InternalApi {

    static final String DEADLINE = "X-Deadline";

    private InternalApi() {
    }

    @RestController
    @Fallback
    @Profile("ledger")
    @RequiredArgsConstructor
    static class Locations implements LocationPort {
        @Delegate
        private final LocationPort locations;
    }

    @RestController
    @Fallback
    @Profile("ledger")
    @RequiredArgsConstructor
    static class Coupons implements CouponPort {
        @Delegate
        private final CouponPort coupons;
    }

    @RestController
    @Fallback
    @Profile("ledger")
    @RequiredArgsConstructor
    static class Payments implements OrderLedger {
        @Delegate
        private final OrderLedger ledger;
    }

    @RestController
    @Fallback
    @Profile("order")
    @RequiredArgsConstructor
    static class Catalog implements CatalogItems {
        @Delegate
        private final CatalogItems catalog;
    }

    @RestController
    @Fallback
    @Profile("order")
    @RequiredArgsConstructor
    static class Numbers implements OrderStock.OrderNumbers {
        @Delegate
        private final OrderStock.OrderNumbers orders;
    }

    @RestController
    @Fallback
    @Profile("inventory")
    @RequiredArgsConstructor
    static class Stock implements OrderStock {
        @Delegate
        private final OrderStock stock;
    }

    /** Membawa SKU dan sisanya, yang di jawaban umum hanya ada sebagai kalimat. */
    @RestControllerAdvice(assignableTypes = Stock.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class StockErrors {

        @ExceptionHandler
        ResponseEntity<ProblemDetailResponse> insufficient(InsufficientStockException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(new ProblemDetailResponse("about:blank", "Insufficient Stock", HttpStatus.CONFLICT.value(),
                            ex.getMessage(), null, ApiErrorCodes.STOCK_INSUFFICIENT, LocalDateTime.now(),
                            List.of(ex.getSku(), String.valueOf(ex.getAvailable()))));
        }
    }

    /**
     * Menolak permintaan yang pengirimnya sudah berhenti menunggu. Tanpa ini, permintaan yang lama antre bisa menahan
     * stok atau voucher setelah pesanannya dibatalkan.
     */
    @Component
    static class DeadlineFilter extends OncePerRequestFilter {

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return request.getHeader(DEADLINE) == null || !request.getRequestURI().startsWith("/internal/");
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (Long.parseLong(request.getHeader(DEADLINE)) < System.currentTimeMillis()) {
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
