package com.kiosq.zledger.remote;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Berdiri di antara dua service dan menirukan jaringan yang buruk.
 */
class FaultProxy implements AutoCloseable {

    private static final Set<String> HOP_HEADERS =
            Set.of("host", "connection", "content-length", "upgrade", "http2-settings", "transfer-encoding", "expect");

    private final int port;
    private final String target;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private HttpServer server;
    /** Permintaan yang path-nya memuat ini dikerjakan, tetapi jawabannya hilang. */
    private volatile String lostAnswer;

    FaultProxy(int port, String target) {
        this.port = port;
        this.target = target;
        connect();
    }

    void loseAnswersOf(String path) {
        lostAnswer = path;
    }

    void heal() {
        lostAnswer = null;
        if (server == null) {
            connect();
        }
    }

    /** Service-nya mati: sambungan langsung ditolak. */
    final void disconnect() {
        server.stop(0);
        server = null;
    }

    private void connect() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 200);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        server.setExecutor(pool);
        server.createContext("/", this::forward);
        server.start();
    }

    private void forward(HttpExchange exchange) {
        try (exchange) {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(target + exchange.getRequestURI()))
                    .method(exchange.getRequestMethod(),
                            HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()));
            exchange.getRequestHeaders().forEach((name, values) -> {
                if (!HOP_HEADERS.contains(name.toLowerCase())) {
                    values.forEach(value -> request.header(name, value));
                }
            });
            HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            String lost = lostAnswer;
            if (lost != null && exchange.getRequestURI().getPath().contains(lost)) {
                return;
            }
            response.headers().firstValue("Content-Type")
                    .ifPresent(type -> exchange.getResponseHeaders().set("Content-Type", type));
            exchange.sendResponseHeaders(response.statusCode(), response.body().length == 0 ? -1 : response.body().length);
            if (response.body().length > 0) {
                exchange.getResponseBody().write(response.body());
            }
        } catch (IOException ex) {
            // Penerimanya sudah pergi.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
        }
        pool.shutdownNow();
    }
}
