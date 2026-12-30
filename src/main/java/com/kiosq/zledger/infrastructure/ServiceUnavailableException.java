package com.kiosq.zledger.infrastructure;

import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Service lain tidak menjawab.
 */
@Getter
public class ServiceUnavailableException extends ResponseStatusException {

    /** Permintaannya sudah terkirim, jadi mungkin tetap dikerjakan walau jawabannya tidak sampai. */
    private final boolean maybeDone;

    public ServiceUnavailableException(String message, boolean maybeDone, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, message, cause);
        this.maybeDone = maybeDone;
    }
}
