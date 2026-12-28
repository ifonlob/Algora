package es.retolab;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

final class SimulatedJudgeServer implements AutoCloseable {

    record RecordedRequest(String method, String path, Headers headers) {}

    record MockResponse(int status, Map<String, List<String>> headers, byte[] body) {
        static MockResponse json(int status, String body) {
            return new MockResponse(status,
                    Map.of("Content-Type", List.of("application/json; charset=utf-8")),
                    body.getBytes(StandardCharsets.UTF_8));
        }

        static MockResponse raw(int status, String contentType, byte[] body, Map<String, List<String>> extraHeaders) {
            var all = new java.util.LinkedHashMap<String, List<String>>();
            if (contentType != null) all.put("Content-Type", List.of(contentType));
            if (extraHeaders != null) all.putAll(extraHeaders);
            return new MockResponse(status, all, body);
        }

        static MockResponse status(int status, Map<String, List<String>> headers) {
            return new MockResponse(status, headers == null ? Map.of() : headers, new byte[0]);
        }
    }

    private final HttpServer server;
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maxInFlight = new AtomicInteger();
    private volatile Function<RecordedRequest, MockResponse> handler;

    SimulatedJudgeServer() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.handler = req -> MockResponse.status(404, Map.of());
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void onRequest(Function<RecordedRequest, MockResponse> handler) {
        this.handler = handler;
    }

    void resetStats() {
        requests.clear();
        maxInFlight.set(0);
    }

    List<RecordedRequest> requests() {
        return List.copyOf(requests);
    }

    int requestCount() {
        return requests.size();
    }

    int maxConcurrent() {
        return maxInFlight.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        int active = inFlight.incrementAndGet();
        maxInFlight.accumulateAndGet(active, Math::max);
        try {
            RecordedRequest recorded = new RecordedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().toString(),
                    copyHeaders(exchange.getRequestHeaders()));
            requests.add(recorded);
            MockResponse response = handler.apply(recorded);
            if (response.headers() != null) {
                for (var entry : response.headers().entrySet()) {
                    for (String value : entry.getValue()) {
                        exchange.getResponseHeaders().add(entry.getKey(), value);
                    }
                }
            }
            byte[] body = response.body() == null ? new byte[0] : response.body();
            if (body.length == 0) {
                exchange.sendResponseHeaders(response.status(), -1);
            } else {
                exchange.sendResponseHeaders(response.status(), body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        } finally {
            inFlight.decrementAndGet();
            exchange.close();
        }
    }

    private static Headers copyHeaders(Headers source) {
        Headers copy = new Headers();
        source.forEach((k, v) -> copy.put(k, List.copyOf(v)));
        return copy;
    }

    static byte[] gzip(byte[] input) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(input);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] deflate(byte[] input) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (DeflaterOutputStream def = new DeflaterOutputStream(out)) {
                def.write(input);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String submissionJson(String num, String userId, String problemNum,
                                 String language, String result,
                                 Integer execMs, Integer memKib, Integer ranking,
                                 String dateLiteral) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"num\":").append(num).append(',');
        sb.append("\"user\":{\"id\":").append(userId)
                .append(",\"name\":\"Nombre Privado\",\"avatar\":\"https://example.invalid/a.png\"},");
        sb.append("\"problem\":{\"num\":").append(problemNum).append(",\"title\":\"Reto sintético\"},");
        sb.append("\"language\":\"").append(language).append("\",");
        sb.append("\"result\":\"").append(result).append('"');
        if (execMs != null) sb.append(",\"executionTime\":").append(execMs);
        if (memKib != null) sb.append(",\"memoryUsed\":").append(memKib);
        if (ranking != null) sb.append(",\"ranking\":").append(ranking);
        if (dateLiteral != null) sb.append(",\"submissionDate\":").append(dateLiteral);
        sb.append(",\"nextLink\":\"https://evil.invalid/should-never-follow\"");
        sb.append('}');
        return sb.toString();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
