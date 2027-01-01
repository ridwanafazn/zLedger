package com.kiosq.zledger.infrastructure.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Jejak permintaan yang sedang berjalan dalam bentuk W3C, untuk disimpan bersama event yang dikirim belakangan.
 */
@Component
@RequiredArgsConstructor
public class TraceParent {

    public static final String HEADER = "traceparent";

    private final ObjectProvider<Tracer> tracer;

    /** @return {@code null} di luar permintaan yang dilacak */
    public String current() {
        Tracer active = tracer.getIfAvailable();
        Span span = active == null ? null : active.currentSpan();
        if (span == null) {
            return null;
        }
        TraceContext context = span.context();
        if (context.traceId().isEmpty() || context.spanId().isEmpty()) {
            return null;
        }
        return "00-" + context.traceId() + "-" + context.spanId() + "-"
                + (Boolean.TRUE.equals(context.sampled()) ? "01" : "00");
    }
}
