package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BridgeControlSocketServerTest {
    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private final ObjectMapper json = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void bindsPrivateSocketAuthenticatesTokenAndBroadcastsEvents() throws Exception {
        Path sock = tempDir.resolve("run/bridge.sock");
        try (BridgeControlSocketServer server = new BridgeControlSocketServer(sock.toString(), 18741)) {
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
        assertThatThrownBy(() -> new BridgeControlSocketServer(link.resolve("bridge.sock").toString(), 18741))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("enlace simbólico");
    }
}
