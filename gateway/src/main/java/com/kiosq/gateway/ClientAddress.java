package com.kiosq.gateway;

import org.springframework.cloud.gateway.filter.headers.HttpHeadersFilter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.util.List;

/**
 * Memberi tahu service alamat asli pemanggil, dipakai untuk membatasi percobaan login dan menyusun URL di Swagger.
 * Header kiriman pemanggil dibuang, karena isinya bisa dipalsukan. Gateway ini harus menjadi yang paling luar.
 */
@Component
class ClientAddress implements HttpHeadersFilter {

    private static final List<String> SENT_BY_CLIENT = List.of("Forwarded", "X-Forwarded-For", "X-Forwarded-Host",
            "X-Forwarded-Port", "X-Forwarded-Proto", "X-Forwarded-Prefix", "X-Real-IP");

    @Override
    public HttpHeaders filter(HttpHeaders input, ServerWebExchange exchange) {
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(input);
        SENT_BY_CLIENT.forEach(headers::remove);
        var request = exchange.getRequest();
        if (request.getRemoteAddress() != null && request.getRemoteAddress().getAddress() != null) {
            headers.set("X-Forwarded-For", request.getRemoteAddress().getAddress().getHostAddress());
        }
        headers.set("X-Forwarded-Proto", request.getURI().getScheme());
        String host = request.getHeaders().getFirst(HttpHeaders.HOST);
        if (host != null) {
            headers.set("X-Forwarded-Host", host);
        }
        return headers;
    }
}
