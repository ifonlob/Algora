package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.Set;
import java.util.UUID;
import jdk.net.ExtendedSocketOptions;
import jdk.net.UnixDomainPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

@Timeout(20)
class BridgeControlSocketServerTest {
    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String EXT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private final ObjectMapper json = new ObjectMapper();

    @TempDir
    Path tempDir;

    private BridgeControlSocketServer server(Path socket) {
        Clock clock = Clock.systemUTC();
        Path g1 = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(tempDir, clock, Set.of(EXT_A));
        var security = new JudgeBridgeSecurity(mock(Db.class), true, Set.of(EXT_A), clock, 18741, g1);
        return new BridgeControlSocketServer(socket.toString(), 18741, () -> security);
    }

    private AnnotationConfigApplicationContext context(String ids, Path g1) {
        var context = new AnnotationConfigApplicationContext();
        TestPropertyValues.of(
                "server.port=39119",
                "retolab.desktop.bridge-socket=" + tempDir.resolve("run/bridge.sock"),
                "retolab.judge.bridge-enabled=true",
                "retolab.judge.bridge-extension-ids=" + ids,
                "retolab.judge.bridge-g1-auth-file=" + g1
        ).applyTo(context);
        context.registerBean(Db.class, () -> mock(Db.class));
        context.register(JudgeBridgeSecurity.class, BridgeControlSocketServer.class);
        context.refresh();
        return context;
    }

    private String auth(BridgeControlSocketServer server, String id) throws Exception {
        return json.createObjectNode().put("type", "AUTH").put("protocolVersion", 1)
                .put("token", Files.readString(server.tokenPath())).put("extensionId", id).toString();
    }

    private void assertRejected(BridgeControlSocketServer server, String frame, String code) throws Exception {
        assertRejected(server, frame.getBytes(StandardCharsets.UTF_8), code);
    }

    private void assertRejected(BridgeControlSocketServer server, byte[] frame, String code) throws Exception {
        try (var client = SocketChannel.open(UnixDomainSocketAddress.of(server.socketPath()))) {
            Channels.newOutputStream(client).write(frame);
            client.shutdownOutput();
            var reader = new BufferedReader(Channels.newReader(client, StandardCharsets.UTF_8));
            if (code != null) {
                var response = json.readTree(reader.readLine());
                assertThat(response.path("type").asText()).isEqualTo("ERROR");
                assertThat(response.path("code").asText()).isEqualTo(code);
            }
            assertThat(reader.readLine()).isNull();
            assertThat(server.connectedClients()).isZero();
        }
    }

    @Test
    void requiresConfiguredExtensionAndCurrentG1EvenWithValidToken() throws Exception {
        Path g1 = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(tempDir, Clock.systemUTC(), Set.of(EXT_B));
        try (var context = context(EXT_B, g1)) {
            var server = context.getBean(BridgeControlSocketServer.class);
            assertRejected(server, auth(server, EXT_A) + "\n", "unauthorized");
            try (var client = SocketChannel.open(UnixDomainSocketAddress.of(server.socketPath()))) {
                var writer = Channels.newWriter(client, StandardCharsets.UTF_8);
                writer.write(auth(server, EXT_B) + "\n");
                writer.flush();
                var reader = new BufferedReader(Channels.newReader(client, StandardCharsets.UTF_8));
                assertThat(json.readTree(reader.readLine()).path("type").asText()).isEqualTo("BRIDGE_READY");
                client.shutdownOutput();
                assertThat(reader.readLine()).isNull();
            }
            Files.delete(g1);
            assertRejected(server, auth(server, EXT_B) + "\n", "unauthorized");
        }
    }

    @Test
    void rejectsMissingOrAmbiguousDesktopIdentity() throws Exception {
        Path g1 = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(tempDir, Clock.systemUTC(), Set.of(EXT_A, EXT_B));
        for (String ids : new String[] {"", EXT_A + "," + EXT_B}) {
            try (var context = context(ids, g1)) {
                var server = context.getBean(BridgeControlSocketServer.class);
                assertRejected(server, auth(server, EXT_A) + "\n", "unauthorized");
            }
        }
    }

    @Test
    void requiresExactAuthSchemaAndCompleteFrame() throws Exception {
        try (var server = server(tempDir.resolve("run/bridge.sock"))) {
            String valid = auth(server, EXT_A);
            assertRejected(server, valid.replace("}", ",\"extra\":true}\n"), "invalid_auth");
            assertRejected(server, valid.replace("\"" + EXT_A + "\"", "null") + "\n", "invalid_auth");
            assertRejected(server, valid.replace("\"" + Files.readString(server.tokenPath()) + "\"", "123") + "\n", "invalid_auth");
            assertRejected(server, valid.replace("}", ",\"type\":\"AUTH\"}\n"), null);
            assertRejected(server, valid + "{}\n", null);
            assertRejected(server, valid, null);
            byte[] malformed = (valid + "\n").getBytes(StandardCharsets.UTF_8);
            malformed[valid.indexOf(EXT_A)] = (byte) 0xff;
            assertRejected(server, malformed, null);
        }
    }

    @Test
    void refusesForeignOrUnavailablePeerBeforeReadingAuth() throws Exception {
        try (var server = server(tempDir.resolve("run/bridge.sock"))) {
            var foreign = mock(SocketChannel.class);
            when(foreign.getOption(ExtendedSocketOptions.SO_PEERCRED))
                    .thenReturn(new UnixDomainPrincipal(() -> "foreign", () -> "group"));
            var unavailable = mock(SocketChannel.class);
            when(unavailable.getOption(ExtendedSocketOptions.SO_PEERCRED)).thenThrow(new UnsupportedOperationException());
            for (var channel : new SocketChannel[] {foreign, unavailable, mock(SocketChannel.class)}) {
                when(channel.read(any(ByteBuffer.class))).thenReturn(-1);
                ReflectionTestUtils.invokeMethod(server, "handleClient", channel);
                verify(channel).getOption(ExtendedSocketOptions.SO_PEERCRED);
                verify(channel, never()).read(any(ByteBuffer.class));
                verify(channel).close();
            }
        }
    }

    @Test
    void bindsPrivateSocketAuthenticatesTokenAndBroadcastsEvents() throws Exception {
        Path sock = tempDir.resolve("run/bridge.sock");
        try (BridgeControlSocketServer server = server(sock)) {
            assertThat(server.isActive()).isTrue();
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(sock))).isEqualTo("rw-------");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(server.tokenPath()))).isEqualTo("rw-------");
            String token = Files.readString(server.tokenPath(), StandardCharsets.US_ASCII);

            // 1. Token inválido rechazado
            try (SocketChannel bad = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                bad.connect(UnixDomainSocketAddress.of(sock));
                var writer = new BufferedWriter(Channels.newWriter(bad, StandardCharsets.UTF_8));
                var reader = new BufferedReader(Channels.newReader(bad, StandardCharsets.UTF_8));
                writer.write("{\"type\":\"AUTH\",\"protocolVersion\":1,\"token\":\"deadbeef\",\"extensionId\":\"" + EXT_A + "\"}\n");
                writer.flush();
                JsonNode reply = json.readTree(reader.readLine());
                assertThat(reply.path("type").asText()).isEqualTo("ERROR");
                assertThat(reply.path("code").asText()).isEqualTo("unauthorized");
            }
            assertThat(server.connectedClients()).isZero();

            // 2. Dos clientes válidos reciben BRIDGE_READY, WAKE_PENDING, SESSION_REVOKED y SESSION_EXPIRED
            try (SocketChannel c1 = SocketChannel.open(StandardProtocolFamily.UNIX);
                 SocketChannel c2 = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                c1.connect(UnixDomainSocketAddress.of(sock));
                c2.connect(UnixDomainSocketAddress.of(sock));
                var w1 = new BufferedWriter(Channels.newWriter(c1, StandardCharsets.UTF_8));
                var r1 = new BufferedReader(Channels.newReader(c1, StandardCharsets.UTF_8));
                var w2 = new BufferedWriter(Channels.newWriter(c2, StandardCharsets.UTF_8));
                var r2 = new BufferedReader(Channels.newReader(c2, StandardCharsets.UTF_8));

                String authLine = "{\"type\":\"AUTH\",\"protocolVersion\":1,\"token\":\"" + token + "\",\"extensionId\":\"" + EXT_A + "\"}\n";
                w1.write(authLine); w1.flush();
                w2.write(authLine); w2.flush();

                JsonNode ready1 = json.readTree(r1.readLine());
                JsonNode ready2 = json.readTree(r2.readLine());
                assertThat(ready1.path("type").asText()).isEqualTo("BRIDGE_READY");
                assertThat(ready1.path("bridgePort").asInt()).isEqualTo(18741);
                assertThat(ready2.path("type").asText()).isEqualTo("BRIDGE_READY");
                assertThat(server.connectedClients()).isEqualTo(2);

                w1.write("{\"type\":\"PING\",\"protocolVersion\":1,\"requestId\":\"p1\"}\n");
                w1.flush();
                JsonNode pong = json.readTree(r1.readLine());
                assertThat(pong.path("type").asText()).isEqualTo("PONG");
                assertThat(pong.path("requestId").asText()).isEqualTo("p1");

                UUID intentId = UUID.randomUUID();
                server.notifyWakePending(intentId, 116);
                JsonNode wake1 = json.readTree(r1.readLine());
                JsonNode wake2 = json.readTree(r2.readLine());
                assertThat(wake1.path("type").asText()).isEqualTo("WAKE_PENDING");
                assertThat(wake1.path("intentId").asText()).isEqualTo(intentId.toString());
                assertThat(wake1.path("problemId").asInt()).isEqualTo(116);
                assertThat(wake2.path("intentId").asText()).isEqualTo(intentId.toString());

                server.notifySessionRevoked("manual_revoke");
                assertThat(json.readTree(r1.readLine()).path("reason").asText()).isEqualTo("manual_revoke");
                assertThat(json.readTree(r2.readLine()).path("type").asText()).isEqualTo("SESSION_REVOKED");

                server.notifySessionExpired();
                assertThat(json.readTree(r1.readLine()).path("type").asText()).isEqualTo("SESSION_EXPIRED");
                assertThat(json.readTree(r2.readLine()).path("type").asText()).isEqualTo("SESSION_EXPIRED");
            }
        }
        assertThat(sock).doesNotExist();
        assertThat(tempDir.resolve("run/" + BridgeControlSocketServer.CONTROL_TOKEN_NAME)).doesNotExist();
    }

    @Test
    void rejectsSymlinkSocketDirectory() throws Exception {
        Path real = tempDir.resolve("real");
        Files.createDirectories(real);
        Path link = tempDir.resolve("link");
        Files.createSymbolicLink(link, real);
        assertThatThrownBy(() -> server(link.resolve("bridge.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enlace simbólico");
    }

    @Test
    void enforcesMaxClientsPreAuthAndStrictProtocolVersionAndPing() throws Exception {
        Path sock = tempDir.resolve("run-limits/bridge.sock");
        try (BridgeControlSocketServer server = server(sock)) {
            String token = Files.readString(server.tokenPath(), StandardCharsets.US_ASCII);

            // Reject non-integer protocolVersion
            try (SocketChannel badVer = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                badVer.connect(UnixDomainSocketAddress.of(sock));
                var writer = new BufferedWriter(Channels.newWriter(badVer, StandardCharsets.UTF_8));
                var reader = new BufferedReader(Channels.newReader(badVer, StandardCharsets.UTF_8));
                writer.write("{\"type\":\"AUTH\",\"protocolVersion\":\"1\",\"token\":\"" + token + "\",\"extensionId\":\"" + EXT_A + "\"}\n");
                writer.flush();
                JsonNode reply = json.readTree(reader.readLine());
                assertThat(reply.path("type").asText()).isEqualTo("ERROR");
                assertThat(reply.path("code").asText()).isEqualTo("invalid_auth");
            }

            // Reject PING with oversized requestId
            try (SocketChannel pingBad = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                pingBad.connect(UnixDomainSocketAddress.of(sock));
                var writer = new BufferedWriter(Channels.newWriter(pingBad, StandardCharsets.UTF_8));
                var reader = new BufferedReader(Channels.newReader(pingBad, StandardCharsets.UTF_8));
                writer.write("{\"type\":\"AUTH\",\"protocolVersion\":1,\"token\":\"" + token + "\",\"extensionId\":\"" + EXT_A + "\"}\n");
                writer.flush();
                assertThat(json.readTree(reader.readLine()).path("type").asText()).isEqualTo("BRIDGE_READY");
                writer.write("{\"type\":\"PING\",\"protocolVersion\":1,\"requestId\":\"" + "x".repeat(80) + "\"}\n");
                writer.flush();
                assertThat(json.readTree(reader.readLine()).path("code").asText()).isEqualTo("invalid_ping");
            }

            // Pre-auth connections are bounded by MAX_CLIENTS
            java.util.List<SocketChannel> held = new java.util.ArrayList<>();
            try {
                for (int i = 0; i < BridgeControlSocketServer.MAX_CLIENTS + 6; i++) {
                    SocketChannel ch = SocketChannel.open(StandardProtocolFamily.UNIX);
                    ch.connect(UnixDomainSocketAddress.of(sock));
                    held.add(ch);
                }
                Thread.sleep(150);
                assertThat(server.activeConnections())
                        .isBetween(1, BridgeControlSocketServer.MAX_CLIENTS);
                int closedByLimit = 0;
                java.nio.ByteBuffer probe = java.nio.ByteBuffer.allocate(1);
                for (SocketChannel ch : held) {
                    ch.configureBlocking(false);
                    if (ch.read(probe) < 0) {
                        closedByLimit++;
                    }
                    probe.clear();
                }
                assertThat(closedByLimit).isGreaterThanOrEqualTo(6);
                // Async broadcast returns immediately even with slow/idle clients
                server.notifyWakePending(UUID.randomUUID(), 116);
            } finally {
                for (SocketChannel ch : held) ch.close();
            }
        }
    }

    @Test
    void protectsSessionRevokedFromWakePendingBurstEviction() throws Exception {
        Path sock = tempDir.resolve("run-evict/bridge.sock");
        try (BridgeControlSocketServer server = server(sock)) {
            String token = Files.readString(server.tokenPath(), StandardCharsets.US_ASCII);
            try (SocketChannel client = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                client.connect(UnixDomainSocketAddress.of(sock));
                var writer = new BufferedWriter(Channels.newWriter(client, StandardCharsets.UTF_8));
                var reader = new BufferedReader(Channels.newReader(client, StandardCharsets.UTF_8));
                writer.write("{\"type\":\"AUTH\",\"protocolVersion\":1,\"token\":\"" + token + "\",\"extensionId\":\"" + EXT_A + "\"}\n");
                writer.flush();
                assertThat(json.readTree(reader.readLine()).path("type").asText()).isEqualTo("BRIDGE_READY");

                for (int i = 0; i < 200; i++) {
                    server.notifyWakePending(UUID.randomUUID(), 116);
                }
                server.notifySessionRevoked("manual_revoke");
                for (int i = 0; i < 200; i++) {
                    server.notifyWakePending(UUID.randomUUID(), 116);
                }

                boolean sawRevoked = false;
                for (int i = 0; i < 420; i++) {
                    String line = reader.readLine();
                    if (line == null) break;
                    JsonNode msg = json.readTree(line);
                    if ("SESSION_REVOKED".equals(msg.path("type").asText())
                            && "manual_revoke".equals(msg.path("reason").asText())) {
                        sawRevoked = true;
                        break;
                    }
                }
                assertThat(sawRevoked).isTrue();
            }
        }
    }
}
