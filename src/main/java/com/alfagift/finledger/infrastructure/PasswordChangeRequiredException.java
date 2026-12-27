package com.alfagift.finledger.infrastructure;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Dilempar ketika login memakai password sementara yang benar: pemilik akun harus membuat password baru dulu.
 */
public class PasswordChangeRequiredException extends ResponseStatusException {

    public PasswordChangeRequiredException() {
        super(HttpStatus.FORBIDDEN, "Password sementara harus diganti sebelum masuk");
    }
}
