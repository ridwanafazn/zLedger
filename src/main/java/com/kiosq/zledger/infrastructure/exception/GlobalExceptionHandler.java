package com.kiosq.zledger.infrastructure.exception;

import com.kiosq.zledger.infrastructure.TooManyAttemptsException;
import com.kiosq.zledger.infrastructure.PasswordChangeRequiredException;
import com.kiosq.zledger.infrastructure.IdempotencyRejectedException;
import com.kiosq.zledger.infrastructure.InsufficientBalanceException;
import com.kiosq.zledger.infrastructure.ResourceConflictException;
import com.kiosq.zledger.infrastructure.storage.BlobNotFoundException;
import com.kiosq.zledger.inventory.InsufficientStockException;
import com.kiosq.zledger.order.OrderExpiredException;
import com.kiosq.zledger.order.PriceChangedException;
import com.kiosq.zledger.infrastructure.storage.BlobStorageException;
import jakarta.persistence.EntityNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.TransactionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Penangani pengecualian global dengan format <b>RFC 7807 Problem Details</b>.
 * <p>
 * Semua error dikembalikan sebagai {@code application/problem+json} dengan field
 * standar {@code type, title, status, detail, instance} plus ekstensi
 * {@code errorCode, timestamp, errors} agar klien mobile dapat menangani error
 * secara deterministik tanpa mem-parsing string.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    private static final String TYPE_BASE = "https://api.finledger.com/errors/";

    /**
     * Representasi RFC 7807 dengan ekstensi proyek.
     */
    public record ProblemDetailResponse(
            String type,
            String title,
            int status,
            String detail,
            String instance,
            String errorCode,
            LocalDateTime timestamp,
            List<String> errors
    ) {
    }

    @ExceptionHandler(InsufficientBalanceException.class)
    public ResponseEntity<ProblemDetailResponse> handleInsufficientBalance(
            InsufficientBalanceException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Insufficient Balance",
                ApiErrorCodes.BALANCE_INSUFFICIENT, ex.getReason(), null, request);
    }

    @ExceptionHandler(IdempotencyRejectedException.class)
    public ResponseEntity<ProblemDetailResponse> handleIdempotencyRejected(
            IdempotencyRejectedException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Idempotency Conflict",
                ApiErrorCodes.IDEMPOTENCY_REJECTED, ex.getReason(), null, request);
    }

    @ExceptionHandler(PasswordChangeRequiredException.class)
    public ResponseEntity<ProblemDetailResponse> handlePasswordChangeRequired(
            PasswordChangeRequiredException ex, WebRequest request) {
        return build(HttpStatus.FORBIDDEN, "Password Change Required",
                ApiErrorCodes.PASSWORD_CHANGE_REQUIRED, ex.getReason(), null, request);
    }

    @ExceptionHandler(TooManyAttemptsException.class)
    public ResponseEntity<ProblemDetailResponse> handleTooManyAttempts(
            TooManyAttemptsException ex, WebRequest request) {
        ResponseEntity<ProblemDetailResponse> response = build(HttpStatus.TOO_MANY_REQUESTS, "Too Many Attempts",
                ApiErrorCodes.TOO_MANY_ATTEMPTS, ex.getReason(), null, request);
        return ResponseEntity.status(response.getStatusCode()).headers(ex.getHeaders())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(response.getBody());
    }

    @ExceptionHandler(ResourceConflictException.class)
    public ResponseEntity<ProblemDetailResponse> handleResourceConflict(
            ResourceConflictException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Conflict",
                ApiErrorCodes.CONFLICT, ex.getMessage(), null, request);
    }

    @ExceptionHandler(InsufficientStockException.class)
    public ResponseEntity<ProblemDetailResponse> handleInsufficientStock(
            InsufficientStockException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Insufficient Stock",
                ApiErrorCodes.STOCK_INSUFFICIENT, ex.getMessage(), null, request);
    }

    @ExceptionHandler(PriceChangedException.class)
    public ResponseEntity<ProblemDetailResponse> handlePriceChanged(PriceChangedException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Price Changed",
                ApiErrorCodes.PRICE_CHANGED, ex.getMessage(), null, request);
    }

    @ExceptionHandler(OrderExpiredException.class)
    public ResponseEntity<ProblemDetailResponse> handleOrderExpired(OrderExpiredException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Order Expired",
                ApiErrorCodes.ORDER_EXPIRED, ex.getMessage(), null, request);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetailResponse> handleOptimisticLock(
            OptimisticLockingFailureException ex, WebRequest request) {
        return build(HttpStatus.CONFLICT, "Conflict", ApiErrorCodes.CONFLICT,
                "Data ini baru saja diubah orang lain. Muat ulang lalu coba lagi", null, request);
    }

    @ExceptionHandler(EntityNotFoundException.class)
    public ResponseEntity<ProblemDetailResponse> handleNotFound(
            EntityNotFoundException ex, WebRequest request) {
        return build(HttpStatus.NOT_FOUND, "Resource Not Found",
                ApiErrorCodes.NOT_FOUND, ex.getMessage(), null, request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetailResponse> handleDataIntegrity(
            DataIntegrityViolationException ex, WebRequest request) {
        log.warn("Pelanggaran constraint basis data: {}", ex.getMostSpecificCause().getMessage());
        return build(HttpStatus.CONFLICT, "Data Conflict",
                ApiErrorCodes.CONFLICT,
                "Permintaan bertentangan dengan data yang sudah ada (kemungkinan duplikat)",
                null, request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetailResponse> handleIllegalArgument(
            IllegalArgumentException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid Request",
                ApiErrorCodes.INVALID_REQUEST, ex.getMessage(), null, request);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetailResponse> handleMissingHeader(
            MissingRequestHeaderException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Missing Required Header",
                ApiErrorCodes.MISSING_HEADER,
                "Header wajib tidak ditemukan: " + ex.getHeaderName(), null, request);
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ProblemDetailResponse> handleMissingPart(
            MissingServletRequestPartException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Missing Required Part",
                ApiErrorCodes.VALIDATION_ERROR,
                "Bagian multipart wajib tidak ditemukan: " + ex.getRequestPartName(), null, request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ProblemDetailResponse> handleMaxUploadSize(
            MaxUploadSizeExceededException ex, WebRequest request) {
        return build(HttpStatus.PAYLOAD_TOO_LARGE, "Payload Too Large",
                ApiErrorCodes.PAYLOAD_TOO_LARGE,
                "Ukuran file melebihi batas yang diizinkan server", null, request);
    }

    @ExceptionHandler(BlobNotFoundException.class)
    public ResponseEntity<ProblemDetailResponse> handleBlobNotFound(
            BlobNotFoundException ex, WebRequest request) {
        return build(HttpStatus.NOT_FOUND, "Blob Not Found",
                ApiErrorCodes.NOT_FOUND,
                "File bukti tidak ditemukan pada object storage", null, request);
    }

    @ExceptionHandler(BlobStorageException.class)
    public ResponseEntity<ProblemDetailResponse> handleBlobStorage(
            BlobStorageException ex, WebRequest request) {
        log.error("Object storage gagal: {}", ex.getMessage(), ex.getCause());
        return build(HttpStatus.SERVICE_UNAVAILABLE, "Object Storage Unavailable",
                ApiErrorCodes.SERVICE_UNAVAILABLE,
                "Penyimpanan file sedang tidak tersedia, silakan coba lagi", null, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetailResponse> handleUnreadableBody(
            HttpMessageNotReadableException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Malformed Request Body",
                ApiErrorCodes.INVALID_REQUEST,
                "Body request tidak dapat dibaca atau formatnya tidak valid", null, request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetailResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, WebRequest request) {
        return build(HttpStatus.BAD_REQUEST, "Invalid Request Parameter",
                ApiErrorCodes.INVALID_REQUEST,
                "Nilai parameter '" + ex.getName() + "' tidak valid: " + ex.getValue(), null, request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetailResponse> handleAccessDenied(
            AccessDeniedException ex, WebRequest request) {
        return build(HttpStatus.FORBIDDEN, "Forbidden",
                ApiErrorCodes.FORBIDDEN, ex.getMessage(), null, request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetailResponse> handleValidation(
            MethodArgumentNotValidException ex, WebRequest request) {
        List<String> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .toList();
        return build(HttpStatus.BAD_REQUEST, "Validation Failed",
                ApiErrorCodes.VALIDATION_ERROR, "Satu atau lebih field tidak valid", errors, request);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetailResponse> handleResponseStatus(
            ResponseStatusException ex, WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        String errorCode = switch (status) {
            case NOT_FOUND -> ApiErrorCodes.NOT_FOUND;
            case CONFLICT -> ApiErrorCodes.CONFLICT;
            case BAD_REQUEST -> ApiErrorCodes.INVALID_REQUEST;
            case UNAUTHORIZED -> ApiErrorCodes.UNAUTHORIZED;
            case FORBIDDEN -> ApiErrorCodes.FORBIDDEN;
            case SERVICE_UNAVAILABLE -> ApiErrorCodes.SERVICE_UNAVAILABLE;
            default -> status.is5xxServerError()
                    ? ApiErrorCodes.INTERNAL_SERVER_ERROR : ApiErrorCodes.INVALID_REQUEST;
        };
        return build(status, status.getReasonPhrase(), errorCode,
                ex.getReason() != null ? ex.getReason() : status.getReasonPhrase(), null, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetailResponse> handleGeneric(Exception ex, WebRequest request) {
        // URL tak dikenal, method salah, dan sejenisnya: kesalahan pemanggil, bukan server.
        if (ex instanceof ErrorResponse web && web.getStatusCode().is4xxClientError()) {
            HttpStatus status = HttpStatus.valueOf(web.getStatusCode().value());
            return build(status, status.getReasonPhrase(),
                    status == HttpStatus.NOT_FOUND ? ApiErrorCodes.NOT_FOUND : ApiErrorCodes.INVALID_REQUEST,
                    web.getBody().getDetail(), null, request);
        }
        if (storeUnreachable(ex)) {
            log.error("Database atau Redis tidak menjawab: {}", ex.toString());
            return build(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", ApiErrorCodes.SERVICE_UNAVAILABLE,
                    "Layanan sedang tidak tersedia. Coba lagi sebentar lagi", null, request);
        }
        log.error("Kesalahan tak tertangani: ", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error",
                ApiErrorCodes.INTERNAL_SERVER_ERROR,
                "Terjadi kesalahan internal pada server", null, request);
    }

    /** Pemanggil boleh mengulang dengan kunci yang sama. SQLState 08 = koneksi putus, 57P = server berhenti atau baru menyala. */
    private static boolean storeUnreachable(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof DataAccessResourceFailureException || cause instanceof QueryTimeoutException
                    || cause instanceof CannotCreateTransactionException
                    // Koneksi putus saat commit atau rollback; sebab aslinya sering tanpa SQLState.
                    || cause instanceof TransactionException
                    || cause instanceof SQLException sql && sql.getSQLState() != null
                    && (sql.getSQLState().startsWith("08") || sql.getSQLState().startsWith("57P"))) {
                return true;
            }
        }
        return false;
    }

    private ResponseEntity<ProblemDetailResponse> build(
            HttpStatus status,
            String title,
            String errorCode,
            String detail,
            List<String> errors,
            WebRequest request) {

        ProblemDetailResponse body = new ProblemDetailResponse(
                TYPE_BASE + errorCode.toLowerCase().replace('_', '-'),
                title,
                status.value(),
                detail,
                request.getDescription(false).replace("uri=", ""),
                errorCode,
                LocalDateTime.now(),
                errors
        );

        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(body);
    }
}
