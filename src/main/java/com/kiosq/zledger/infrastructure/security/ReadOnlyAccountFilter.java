package com.kiosq.zledger.infrastructure.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Akun hanya-baca (admin demo yang password-nya publik) boleh melihat semuanya, tetapi tidak
 * mengubah apa pun. Uji Pusat bukti dikecualikan: isinya hanya membaca, atau menulis laporan dan data ujinya
 * sendiri.
 */
class ReadOnlyAccountFilter extends OncePerRequestFilter {

    /** Authority penanda, bukan role: tidak ikut tampil di daftar role. */
    static final String AUTHORITY = "READ_ONLY";

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private static final Set<String> PROOFS = Set.of(
            "/api/v1/reconciliation/runs", "/api/v1/stock/reconciliation",
            "/api/v1/admin/proofs/voucher-race");

    private final SecurityProblemResponseWriter problemWriter;

    ReadOnlyAccountFilter(SecurityProblemResponseWriter problemWriter) {
        this.problemWriter = problemWriter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (SAFE_METHODS.contains(request.getMethod()) || !readOnly() || allowed(request)) {
            chain.doFilter(request, response);
            return;
        }
        problemWriter.write(request, response, HttpStatus.FORBIDDEN, "Forbidden", "READ_ONLY_ACCOUNT",
                "Akun demo ini hanya bisa melihat, tidak bisa mengubah data");
    }

    private static boolean readOnly() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> AUTHORITY.equals(authority.getAuthority()));
    }

    private static boolean allowed(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // Ganti password akun hanya-baca ditolak di UserService, karena endpoint-nya tanpa token.
        return path.startsWith("/api/v1/auth/")
                || ("POST".equals(request.getMethod()) && PROOFS.contains(path));
    }
}
