package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// T16: contrato estricto de JudgeVerdictMapper y endurecimiento de JudgeWsClient
// exclusivamente contra SimulatedJudgeServer en 127.0.0.1.
class JudgeWsClientTest {

    private ObjectMapper json;
    private SimulatedJudgeServer server;
    private JudgeWsClient client;

    @BeforeEach
    void setUp() throws Exception {
        json = new ObjectMapper();
        server = new SimulatedJudgeServer();
        client = new JudgeWsClient(server.baseUri(), json, true);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    // ---- JudgeVerdictMapper ----

    @Test
    void parsesValidAcSubmissionAndPreservesIdsAbove2Pow53() {
        String bigRemote = "9007199254740993"; // 2^53 + 1
        String bigAccount = "9007199254740995";
        String body = SimulatedJudgeServer.submissionJson(
                bigRemote, bigAccount, "116", "JAVA", "AC",
                12, 2048, 7, "1700000000000");

        JudgeVerdictMapper.ParsedSubmission parsed = JudgeVerdictMapper.parse(
                body.getBytes(StandardCharsets.UTF_8), json);

        assertThat(parsed.remoteId()).isEqualTo(bigRemote);
        assertThat(parsed.accountId()).isEqualTo(bigAccount);
        assertThat(parsed.problemId()).isEqualTo(116);
        assertThat(parsed.language()).isEqualTo(Language.JAVA);
        assertThat(parsed.verdictRaw()).isEqualTo("AC");
        assertThat(parsed.verdict()).isEqualTo("AC");
        assertThat(parsed.terminal()).isTrue();
        assertThat(parsed.executionMs()).isEqualTo(12);
        assertThat(parsed.memoryKib()).isEqualTo(2048);
        assertThat(parsed.ranking()).isEqualTo(7);
        assertThat(parsed.submittedAt()).isEqualTo(OffsetDateTime.of(2023, 11, 14, 22, 13, 20, 0, ZoneOffset.UTC));
    }

    @Test
    void parsesAllClosedVocabularyVerdictsAndMetricRules() {
        Map<String, String> expected = Map.ofEntries(
                Map.entry("AC", "AC"),
                Map.entry("PE", "PE"),
                Map.entry("WA", "WA"),
                Map.entry("CE", "CE"),
                Map.entry("RTE", "RTE"),
                Map.entry("TL", "TLE"),
                Map.entry("ML", "MLE"),
                Map.entry("OL", "OTRO"),
                Map.entry("IR", "OTRO"),
                Map.entry("RF", "RF"));

        for (var entry : expected.entrySet()) {
            String raw = entry.getKey();
            String mapped = entry.getValue();
            String body = SimulatedJudgeServer.submissionJson(
                    "12345", "678", "116", "CPP", raw, 42, 1024, 3, "1700000000");
            var parsed = JudgeVerdictMapper.parse(body.getBytes(StandardCharsets.UTF_8), json);

            assertThat(parsed.verdictRaw()).isEqualTo(raw);
            assertThat(parsed.verdict()).isEqualTo(mapped);
            assertThat(parsed.terminal()).isTrue();
            if (List.of("AC", "PE", "WA").contains(mapped)) {
                assertThat(parsed.executionMs()).isEqualTo(42);
                assertThat(parsed.memoryKib()).isEqualTo(1024);
            } else {
                assertThat(parsed.executionMs()).isNull();
                assertThat(parsed.memoryKib()).isNull();
            }
            if ("AC".equals(mapped)) {
                assertThat(parsed.ranking()).isEqualTo(3);
            } else {
                assertThat(parsed.ranking()).isNull();
            }
        }
    }

    @Test
    void parsesIqAsNonTerminalWithNoVerdictOrMetrics() {
        String body = SimulatedJudgeServer.submissionJson(
                "12345", "678", "116", "C", "IQ", 10, 512, 1, "\"2026-01-02T03:04:05Z\"");
        var parsed = JudgeVerdictMapper.parse(body.getBytes(StandardCharsets.UTF_8), json);

        assertThat(parsed.verdictRaw()).isEqualTo("IQ");
        assertThat(parsed.verdict()).isNull();
        assertThat(parsed.terminal()).isFalse();
        assertThat(parsed.executionMs()).isNull();
        assertThat(parsed.memoryKib()).isNull();
        assertThat(parsed.ranking()).isNull();
        assertThat(parsed.submittedAt()).isEqualTo(OffsetDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.UTC));
    }

    @Test
    void missingMetricsAndInvalidDateStayNullNeverZero() {
        String body = SimulatedJudgeServer.submissionJson(
                "12345", "678", "116", "JAVA", "AC", null, null, null, "\"fecha-invalida\"");
        var parsed = JudgeVerdictMapper.parse(body.getBytes(StandardCharsets.UTF_8), json);

        assertThat(parsed.executionMs()).isNull();
        assertThat(parsed.memoryKib()).isNull();
        assertThat(parsed.ranking()).isNull();
        assertThat(parsed.submittedAt()).isNull();
    }

    @Test
    void rejectsNonIntegralIdsFloatsStringsAndUnknownVocab() {
        List<String> invalidBodies = List.of(
                // string num
                "{\"num\":\"123\",\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // float num
                "{\"num\":123.0,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // scientific notation num
                "{\"num\":1e5,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // zero id
                "{\"num\":0,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // 17 digits (> 16)
                "{\"num\":12345678901234567,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // unknown language
                "{\"num\":123,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"PYTHON\",\"result\":\"AC\"}",
                // unknown verdict
                "{\"num\":123,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"ZZZ\"}",
                // negative metric in AC
                "{\"num\":123,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\",\"executionTime\":-1}",
                // ranking 0 in AC
                "{\"num\":123,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\",\"ranking\":0}",
                // duplicate key
                "{\"num\":123,\"num\":124,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"}",
                // trailing token
                "{\"num\":123,\"user\":{\"id\":1},\"problem\":{\"num\":116},\"language\":\"JAVA\",\"result\":\"AC\"} {}");

        for (String bad : invalidBodies) {
            assertThatThrownBy(() -> JudgeVerdictMapper.parse(bad.getBytes(StandardCharsets.UTF_8), json))
                    .isInstanceOf(JudgeVerdictMapper.SchemaException.class);
        }
    }

    // ---- JudgeWsClient origin & DNS guards ----

    @Test
    void enforcesOriginRestrictions() {
        assertThatThrownBy(() -> new JudgeWsClient(URI.create("http://127.0.0.1:8080"), json, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JudgeWsClient(URI.create("https://evil.example"), json, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JudgeWsClient(URI.create("http://example.com:8080"), json, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JudgeWsClient(URI.create("https://aceptaelreto.com/ws/submission/1"), json, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void classifiesPublicAndNonPublicAddressesIncludingMappedIpv6() throws Exception {
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("127.0.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("10.0.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("172.16.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("192.168.1.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("100.64.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("192.0.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("169.254.1.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("224.0.0.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("::192.0.2.1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("64:ff9b::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("64:ff9b:1::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("100::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("2001:db8::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("2001:2::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("2001::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("2002:c000:0201::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("fc00::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("fd12::1"))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("fe80::1"))).isFalse();
        // ::ffff:127.0.0.1 and ::ffff:10.0.0.1
        byte[] mappedLoopback = new byte[]{0,0,0,0,0,0,0,0,0,0,(byte)0xff,(byte)0xff,127,0,0,1};
        byte[] mappedPrivate = new byte[]{0,0,0,0,0,0,0,0,0,0,(byte)0xff,(byte)0xff,10,0,0,1};
        byte[] mappedCgnat = new byte[]{0,0,0,0,0,0,0,0,0,0,(byte)0xff,(byte)0xff,100,64,0,1};
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByAddress(mappedLoopback))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByAddress(mappedPrivate))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByAddress(mappedCgnat))).isFalse();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("93.184.216.34"))).isTrue();
        assertThat(JudgeWsClient.isPublicAddress(InetAddress.getByName("2606:2800:220:1:248:1893:25c8:1946"))).isTrue();
    }

    // ---- JudgeWsClient HTTP behavior ----

    @Test
    void sendsMinimalHeadersWithoutCookiesOrAuthAndValidatesRemoteId() {
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.json(200,
                SimulatedJudgeServer.submissionJson("999", "42", "116", "JAVA", "AC", 5, 1024, 1, "1700000000")));

        var bad = client.fetch("00999");
        assertThat(bad).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);
        assertThat(server.requestCount()).isZero();

        var ok = client.fetch("999");
        assertThat(ok).isInstanceOf(JudgeWsClient.FetchResult.Success.class);
        assertThat(server.requestCount()).isEqualTo(1);
        var req = server.requests().getFirst();
        assertThat(req.method()).isEqualTo("GET");
        assertThat(req.path()).isEqualTo("/ws/submission/999");
        assertThat(req.headers().getFirst("Accept")).isEqualTo("application/json");
        assertThat(req.headers().getFirst("Accept-Encoding")).isEqualTo("identity");
        assertThat(req.headers().containsKey("Cookie")).isFalse();
        assertThat(req.headers().containsKey("Authorization")).isFalse();
    }

    @Test
    void rejectsRedirectsHtmlAndCaptchaWithoutExposingBody() {
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(302,
                Map.of("Location", List.of("https://evil.invalid/login"))));
        var redirect = client.fetch("123");
        assertThat(redirect).isEqualTo(new JudgeWsClient.FetchResult.RedirectRejected(302));
        assertThat(server.requestCount()).isEqualTo(1); // never followed!

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "text/html; charset=utf-8",
                "<html>SECRET-CAPTCHA-TOKEN</html>".getBytes(StandardCharsets.UTF_8), Map.of()));
        var html = client.fetch("123");
        assertThat(html).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);
        assertThat(((JudgeWsClient.FetchResult.InvalidResponse) html).message())
                .doesNotContain("SECRET-CAPTCHA-TOKEN");
    }

    @Test
    void handlesHttpStopWithRetryAfterAndTransient5xx() {
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(429,
                Map.of("Retry-After", List.of("120"))));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(429, Duration.ofSeconds(120)));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(429,
                Map.of("Retry-After", List.of("172800"))));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(429, null));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(403, Map.of()));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(403, null));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(401, Map.of()));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(401, null));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(503, Map.of()));
        assertThat(client.fetch("123"))
                .isInstanceOf(JudgeWsClient.FetchResult.TransientFailure.class);

        // F1: 429 y 403 con cuerpo HTML > 64 KiB siguen devolviendo HttpStop (no body_too_large)
        byte[] largeHtml = ("<html>" + "x".repeat(65537) + "</html>").getBytes(StandardCharsets.UTF_8);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(429, "text/html", largeHtml,
                Map.of("Retry-After", List.of("90"))));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(429, Duration.ofSeconds(90)));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(403, "text/html", largeHtml, Map.of()));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(403, null));
    }

    @Test
    void retryAfterStrictlyFollowsRfc9110AndFailsConservative() {
        var fixedNow = java.time.Instant.parse("2030-06-15T12:00:00Z");
        var fixedClock = java.time.Clock.fixed(fixedNow, ZoneOffset.UTC);

        // Casos válidos
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(Map.of("Retry-After", List.of("60")), (k, v) -> true), fixedClock))
                .isEqualTo(Duration.ofSeconds(60));
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(Map.of("Retry-After", List.of("86400")), (k, v) -> true), fixedClock))
                .isEqualTo(Duration.ofSeconds(86400));
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(
                        Map.of("Retry-After", List.of("Sat, 15 Jun 2030 12:05:00 GMT")), (k, v) -> true), fixedClock))
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(
                        Map.of("Retry-After", List.of("Mon, 01 Jul 2030 12:05:00 GMT")), (k, v) -> true),
                java.time.Clock.fixed(java.time.Instant.parse("2030-07-01T12:00:00Z"), ZoneOffset.UTC)))
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(Map.of("Retry-After", List.of(" \t60\t ")), (k, v) -> true), fixedClock))
                .isEqualTo(Duration.ofSeconds(60));

        // Casos inválidos, ambiguos, múltiples, con signo, cero o fuera de rango -> null (parada hasta revisión)
        List<List<String>> invalidCases = List.of(
                List.of(""),
                List.of("   "),
                List.of("0"),
                List.of("+60"),
                List.of("-60"),
                List.of("86401"),
                List.of("99999999999999999999999"),
                List.of("60s"),
                List.of("\u00A060"),
                List.of("60, 3600"),
                List.of("٦٠"),
                List.of("60", "3600"),
                List.of("60", "60"),
                List.of("60", ""),
                List.of("Sat, 15 Jun 2030 12:00:00 GMT"),
                List.of("Sat, 15 Jun 2030 11:59:59 GMT"),
                List.of("Mon, 17 Jun 2030 12:00:00 GMT"),
                List.of("Sat, 15 Jun 2030 12:05:00 +0000"),
                List.of("Sun, 31 Feb 2030 12:05:00 GMT"),
                List.of("Sat, 15 Jun 2030 12:05:00 GMT, Sat, 15 Jun 2030 12:10:00 GMT"));
        for (var values : invalidCases) {
            var headers = java.net.http.HttpHeaders.of(Map.of("Retry-After", values), (k, v) -> true);
            assertThat(JudgeWsClient.parseRetryAfter(headers, fixedClock))
                    .as("Retry-After=%s", values)
                    .isNull();
        }
        assertThat(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(Map.of(), (k, v) -> true), fixedClock))
                .isNull();

        // Extremo a extremo con servidor HTTP simulado: +60 y múltiples cabeceras => HttpStop(429, null)
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(429,
                Map.of("Retry-After", List.of("+60"))));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(429, null));

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(429,
                Map.of("Retry-After", List.of("60", "3600"))));
        assertThat(client.fetch("123"))
                .isEqualTo(new JudgeWsClient.FetchResult.HttpStop(429, null));
    }

    @Test
    void rejectsOversizedRawBodyAndCompressionBombsAndDisallowedEncodings() {
        byte[] raw65537 = new byte[65537];
        java.util.Arrays.fill(raw65537, (byte) ' ');
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json", raw65537, Map.of()));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        byte[] bombSource = " ".repeat(200_000).getBytes(StandardCharsets.UTF_8);
        byte[] gzipBomb = SimulatedJudgeServer.gzip(bombSource);
        assertThat(gzipBomb.length).isLessThan(1024);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json", gzipBomb,
                Map.of("Content-Encoding", List.of("gzip"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        byte[] deflateBomb = SimulatedJudgeServer.deflate(bombSource);
        assertThat(deflateBomb.length).isLessThan(1024);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json", deflateBomb,
                Map.of("Content-Encoding", List.of("deflate"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        // br unsupported
        byte[] valid = SimulatedJudgeServer.submissionJson("123", "1", "116", "JAVA", "AC", 1, 1, 1, "1700000000")
                .getBytes(StandardCharsets.UTF_8);
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json", valid,
                Map.of("Content-Encoding", List.of("br"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        // chained encoding: gzip, gzip
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json",
                SimulatedJudgeServer.gzip(SimulatedJudgeServer.gzip(valid)),
                Map.of("Content-Encoding", List.of("gzip, gzip"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        // F6: trailing/empty token around comma rejected
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json",
                SimulatedJudgeServer.gzip(valid),
                Map.of("Content-Encoding", List.of("gzip, "))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        // multiple Content-Encoding header lines
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json",
                SimulatedJudgeServer.gzip(valid),
                Map.of("Content-Encoding", List.of("gzip", "gzip"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.InvalidResponse.class);

        // Valid single gzip and valid single deflate succeed
        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json",
                SimulatedJudgeServer.gzip(valid), Map.of("Content-Encoding", List.of("gzip"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.Success.class);

        server.onRequest(req -> SimulatedJudgeServer.MockResponse.raw(200, "application/json",
                SimulatedJudgeServer.deflate(valid), Map.of("Content-Encoding", List.of("deflate"))));
        assertThat(client.fetch("123")).isInstanceOf(JudgeWsClient.FetchResult.Success.class);
    }
}
