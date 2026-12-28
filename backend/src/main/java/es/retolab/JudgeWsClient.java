package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Cliente HTTP aislado de solo lectura (GET) para {@code /ws/submission/{id}}.
 * No comparte {@link HttpClient}, no mantiene cookies, no sigue redirecciones y jamás envía credenciales.
 */
final class JudgeWsClient {
    static final URI PROD_ORIGIN = URI.create("https://aceptaelreto.com");
    static final int MAX_BYTES = 65536;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration MAX_RETRY_AFTER = Duration.ofHours(24);
    private static final Pattern ASCII_DIGITS = Pattern.compile("^[0-9]+$");
    private static final Pattern IMF_FIXDATE = Pattern.compile(
            "^(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), [0-9]{2} "
                    + "(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) "
                    + "[0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2} GMT$");
    private static final DateTimeFormatter IMF_FIXDATE_FORMATTER =
            DateTimeFormatter.ofPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC);

    sealed interface FetchResult {
        record Success(JudgeVerdictMapper.ParsedSubmission submission) implements FetchResult {}
        record HttpStop(int status, Duration retryAfter) implements FetchResult {}
        record RedirectRejected(int status) implements FetchResult {}
        record TransientFailure(String code, String message) implements FetchResult {}
        record InvalidResponse(String code, String message) implements FetchResult {}
    }

    private final URI baseUri;
    private final ObjectMapper json;
    private final boolean allowLoopbackForTests;
    private final Clock clock;
    private final HttpClient client;

    JudgeWsClient(ObjectMapper json) {
        this(PROD_ORIGIN, json, false, Clock.systemUTC());
    }

    JudgeWsClient(URI baseUri, ObjectMapper json, boolean allowLoopbackForTests) {
        this(baseUri, json, allowLoopbackForTests, Clock.systemUTC());
    }

    JudgeWsClient(URI baseUri, ObjectMapper json, boolean allowLoopbackForTests, Clock clock) {
        if (baseUri == null || json == null) {
            throw new IllegalArgumentException("Se requiere origen y ObjectMapper.");
        }
        validateBaseUri(baseUri, allowLoopbackForTests);
        this.baseUri = baseUri;
        this.json = json;
        this.allowLoopbackForTests = allowLoopbackForTests;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build();
    }

    FetchResult fetch(String remoteId) {
        if (remoteId == null || !JudgeVerdictMapper.CANONICAL_ID.matcher(remoteId).matches()) {
            return new FetchResult.InvalidResponse("id_invalido",
                    "El identificador de envío no es numérico canónico.");
        }
        if (!allowLoopbackForTests) {
            try {
                verifyPublicHost(baseUri.getHost());
            } catch (IOException e) {
                return new FetchResult.InvalidResponse("dns_rejected", e.getMessage());
            }
        }

        URI target = baseUri.resolve("/ws/submission/" + remoteId);
        HttpRequest request = HttpRequest.newBuilder(target)
                .GET()
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Accept-Encoding", "identity")
                .build();

        AtomicBoolean overflow = new AtomicBoolean(false);
        var future = client.sendAsync(request, responseInfo -> {
            if (responseInfo.statusCode() != 200) {
                return HttpResponse.BodySubscribers.replacing(new byte[0]);
            }
            if (!isJsonContentType(responseInfo.headers())) {
                return HttpResponse.BodySubscribers.replacing(new byte[0]);
            }
            try {
                resolveEncoding(responseInfo.headers());
            } catch (IOException ignored) {
                return HttpResponse.BodySubscribers.replacing(new byte[0]);
            }
            return HttpResponse.BodySubscribers.fromSubscriber(
                    new BoundedSubscriber(MAX_BYTES, overflow),
                    sub -> sub.buffer.toByteArray());
        });

        HttpResponse<byte[]> response;
        try {
            response = future.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new FetchResult.TransientFailure("timeout", "La consulta al juez superó el tiempo máximo.");
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return new FetchResult.TransientFailure("interrupted", "La consulta al juez fue interrumpida.");
        } catch (ExecutionException e) {
            if (overflow.get()) {
                return new FetchResult.InvalidResponse("body_too_large",
                        "La respuesta en tránsito supera el límite de 64 KiB.");
            }
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) {
                return new FetchResult.TransientFailure("timeout", "La consulta al juez superó el tiempo máximo.");
            }
            return new FetchResult.TransientFailure("io_error", "No se pudo completar la consulta al juez.");
        }

        int status = response.statusCode();
        if (status >= 300 && status < 400) {
            return new FetchResult.RedirectRejected(status);
        }
        if (status == 401 || status == 403 || status == 429) {
            return new FetchResult.HttpStop(status, status == 429 ? parseRetryAfter(response.headers(), clock) : null);
        }
        if (status >= 500 && status < 600) {
            return new FetchResult.TransientFailure("http_" + status,
                    "El juez respondió temporalmente HTTP " + status + ".");
        }
        if (status != 200) {
            return new FetchResult.InvalidResponse("http_" + status,
                    "La consulta al juez devolvió HTTP " + status + ".");
        }
        if (overflow.get()) {
            return new FetchResult.InvalidResponse("body_too_large",
                    "La respuesta en tránsito supera el límite de 64 KiB.");
        }

        if (!isJsonContentType(response.headers())) {
            return new FetchResult.InvalidResponse("invalid_content_type",
                    "La respuesta del juez no es application/json.");
        }

        String encoding;
        try {
            encoding = resolveEncoding(response.headers());
        } catch (IOException e) {
            return new FetchResult.InvalidResponse("invalid_encoding", e.getMessage());
        }

        byte[] wireBody = response.body() == null ? new byte[0] : response.body();
        if (wireBody.length > MAX_BYTES) {
            return new FetchResult.InvalidResponse("body_too_large",
                    "La respuesta en tránsito supera el límite de 64 KiB.");
        }

        byte[] payload;
        try {
            payload = decompressBounded(wireBody, encoding);
        } catch (BodyTooLargeException e) {
            return new FetchResult.InvalidResponse("decompressed_too_large",
                    "La respuesta descomprimida supera el límite de 64 KiB.");
        } catch (IOException e) {
            return new FetchResult.InvalidResponse("invalid_encoding",
                    "No se pudo decodificar la respuesta del juez.");
        }

        if (payload.length == 0) {
            return new FetchResult.InvalidResponse("empty_body", "La respuesta del juez está vacía.");
        }

        try {
            return new FetchResult.Success(JudgeVerdictMapper.parse(payload, json));
        } catch (JudgeVerdictMapper.SchemaException e) {
            return new FetchResult.InvalidResponse(e.code(), e.getMessage());
        }
    }

    private static void validateBaseUri(URI uri, boolean allowLoopbackForTests) {
        String path = uri.getRawPath();
        boolean emptyPath = path == null || path.isEmpty() || "/".equals(path);
        if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getFragment() != null || !emptyPath) {
            throw new IllegalArgumentException("El origen del juez no admite ruta, parámetros ni credenciales.");
        }
        if (allowLoopbackForTests) {
            if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() <= 0) {
                throw new IllegalArgumentException("El modo de pruebas solo admite http://127.0.0.1:<puerto>.");
            }
            return;
        }
        if (!"https".equals(uri.getScheme()) || !"aceptaelreto.com".equals(uri.getHost()) || uri.getPort() != -1) {
            throw new IllegalArgumentException("El único origen permitido en producción es https://aceptaelreto.com.");
        }
    }

    private static void verifyPublicHost(String host) throws IOException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        if (addresses.length == 0) {
            throw new IOException("El origen del juez no resolvió ninguna dirección.");
        }
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IOException("El origen del juez resuelve a una dirección no pública.");
            }
        }
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            int b0 = bytes[0] & 0xff;
            int b1 = bytes[1] & 0xff;
            int b2 = bytes[2] & 0xff;
            int b3 = bytes[3] & 0xff;
            int b4 = bytes[4] & 0xff;
            int b5 = bytes[5] & 0xff;
            int b6 = bytes[6] & 0xff;
            int b7 = bytes[7] & 0xff;
            int b8 = bytes[8] & 0xff;
            int b9 = bytes[9] & 0xff;
            int b10 = bytes[10] & 0xff;
            int b11 = bytes[11] & 0xff;
            // IPv4-mapped IPv6 ::ffff:a.b.c.d
            boolean zeroPrefix10 = b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0 && b4 == 0
                    && b5 == 0 && b6 == 0 && b7 == 0 && b8 == 0 && b9 == 0;
            if (zeroPrefix10 && b10 == 0xff && b11 == 0xff) {
                return isPublicIpv4(bytes[12] & 0xff, bytes[13] & 0xff, bytes[14] & 0xff, bytes[15] & 0xff);
            }
            // ::/96 (unspecified, loopback, deprecated IPv4-compatible)
            if (zeroPrefix10 && b10 == 0 && b11 == 0) {
                return false;
            }
            // NAT64 well-known 64:ff9b::/96
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xff && b3 == 0x9b
                    && b4 == 0 && b5 == 0 && b6 == 0 && b7 == 0
                    && b8 == 0 && b9 == 0 && b10 == 0 && b11 == 0) {
                return false;
            }
            // NAT64 local-use 64:ff9b:1::/48
            if (b0 == 0x00 && b1 == 0x64 && b2 == 0xff && b3 == 0x9b && b4 == 0x00 && b5 == 0x01) {
                return false;
            }
            // Discard-only 100::/64
            if (b0 == 0x01 && b1 == 0x00 && b2 == 0 && b3 == 0 && b4 == 0 && b5 == 0 && b6 == 0 && b7 == 0) {
                return false;
            }
            // Teredo 2001::/32
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
                return false;
            }
            // Benchmarking 2001:2::/48
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02 && b4 == 0x00 && b5 == 0x00) {
                return false;
            }
            // Documentation 2001:db8::/32
            if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0d && b3 == 0xb8) {
                return false;
            }
            // 6to4 2002::/16
            if (b0 == 0x20 && b1 == 0x02) {
                return false;
            }
            // Unique local IPv6 fc00::/7
            if ((b0 & 0xfe) == 0xfc) {
                return false;
            }
            return true;
        }
        if (bytes.length == 4) {
            return isPublicIpv4(bytes[0] & 0xff, bytes[1] & 0xff, bytes[2] & 0xff, bytes[3] & 0xff);
        }
        return false;
    }

    private static boolean isPublicIpv4(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127) return false;
        if (a == 100 && (b & 0xc0) == 0x40) return false; // 100.64.0.0/10 CGNAT
        if (a == 169 && b == 254) return false; // link-local
        if (a == 172 && b >= 16 && b <= 31) return false; // RFC1918
        if (a == 192 && b == 0 && c == 0) return false; // IETF protocol assignments 192.0.0.0/24
        if (a == 192 && b == 168) return false; // RFC1918
        if (a == 192 && b == 0 && c == 2) return false; // TEST-NET-1
        if (a == 198 && (b == 18 || b == 19)) return false; // benchmark
        if (a == 198 && b == 51 && c == 100) return false; // TEST-NET-2
        if (a == 203 && b == 0 && c == 113) return false; // TEST-NET-3
        if (a >= 224) return false; // multicast & reserved
        return true;
    }

    private static boolean isJsonContentType(HttpHeaders headers) {
        return headers.firstValue("content-type")
                .map(raw -> {
                    int semi = raw.indexOf(';');
                    String media = (semi >= 0 ? raw.substring(0, semi) : raw).strip().toLowerCase(Locale.ROOT);
                    return "application/json".equals(media);
                })
                .orElse(false);
    }

    private static String resolveEncoding(HttpHeaders headers) throws IOException {
        List<String> values = headers.allValues("content-encoding");
        if (values.isEmpty()) {
            return "identity";
        }
        List<String> tokens = new ArrayList<>();
        for (String line : values) {
            if (line == null) {
                throw new IOException("Content-Encoding inválido.");
            }
            for (String part : line.split(",", -1)) {
                String token = part.strip().toLowerCase(Locale.ROOT);
                if (token.isEmpty()) {
                    throw new IOException("Content-Encoding contiene valores vacíos o malformados.");
                }
                tokens.add(token);
            }
        }
        if (tokens.size() > 1) {
            throw new IOException("La respuesta contiene múltiples Content-Encoding encadenados.");
        }
        String single = tokens.getFirst();
        return switch (single) {
            case "identity", "gzip", "deflate" -> single;
            default -> throw new IOException("Content-Encoding no soportado.");
        };
    }

    private static byte[] decompressBounded(byte[] wireBody, String encoding) throws IOException {
        if ("identity".equals(encoding)) {
            return wireBody;
        }
        try (InputStream stream = "gzip".equals(encoding)
                ? new GZIPInputStream(new ByteArrayInputStream(wireBody))
                : new InflaterInputStream(new ByteArrayInputStream(wireBody))) {
            byte[] decoded = stream.readNBytes(MAX_BYTES + 1);
            if (decoded.length > MAX_BYTES) {
                throw new BodyTooLargeException();
            }
            return decoded;
        }
    }

    static Duration parseRetryAfter(HttpHeaders headers) {
        return parseRetryAfter(headers, Clock.systemUTC());
    }

    static Duration parseRetryAfter(HttpHeaders headers, Clock clock) {
        if (headers == null || clock == null) {
            return null;
        }
        List<String> all = headers.allValues("retry-after");
        if (all.size() != 1) {
            // Cabecera ausente o múltiples valores (potencialmente discordantes) => parada conservadora.
            return null;
        }
        String raw = all.getFirst();
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String value = trimOws(raw);
        if (value.isEmpty()) {
            return null;
        }
        if (ASCII_DIGITS.matcher(value).matches()) {
            try {
                long seconds = Long.parseLong(value);
                if (seconds <= 0 || seconds > MAX_RETRY_AFTER.toSeconds()) {
                    return null;
                }
                return Duration.ofSeconds(seconds);
            } catch (NumberFormatException overflow) {
                return null;
            }
        }
        if (IMF_FIXDATE.matcher(value).matches()) {
            try {
                ZonedDateTime parsed = ZonedDateTime.parse(value, IMF_FIXDATE_FORMATTER);
                // Exigir coincidencia exacta tras formatear para rechazar fechas imposibles (p. ej. 31 Feb).
                if (!value.equals(IMF_FIXDATE_FORMATTER.format(parsed))) {
                    return null;
                }
                Duration d = Duration.between(clock.instant(), parsed.toInstant());
                if (d.isZero() || d.isNegative() || d.compareTo(MAX_RETRY_AFTER) > 0) {
                    return null;
                }
                return d;
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String trimOws(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && (raw.charAt(start) == ' ' || raw.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (raw.charAt(end - 1) == ' ' || raw.charAt(end - 1) == '\t')) {
            end--;
        }
        return raw.substring(start, end);
    }

    private static final class BodyTooLargeException extends IOException {}

    private static final class BoundedSubscriber implements Flow.Subscriber<List<ByteBuffer>> {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final int limit;
        private final AtomicBoolean overflow;
        private Flow.Subscription subscription;

        BoundedSubscriber(int limit, AtomicBoolean overflow) {
            this.limit = limit;
            this.overflow = overflow;
        }

        @Override
        public void onSubscribe(Flow.Subscription value) {
            this.subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer chunk : buffers) {
                if (chunk.remaining() > limit - buffer.size()) {
                    overflow.set(true);
                    subscription.cancel();
                    throw new IllegalStateException("Límite de respuesta excedido.");
                }
                byte[] bytes = new byte[chunk.remaining()];
                chunk.get(bytes);
                buffer.writeBytes(bytes);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable ignored) {}

        @Override
        public void onComplete() {}
    }
}
