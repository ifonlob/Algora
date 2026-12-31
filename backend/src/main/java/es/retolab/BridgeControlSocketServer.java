package es.retolab;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Servidor de socket de dominio Unix (0600) para el plano de control bidireccional
 * hacia `algora-bridge-host`. No expone puertos TCP adicionales y autentica cada cliente
 * mediante un token aleatorio `0600` comparado en tiempo constante.
 */
@Component
class BridgeControlSocketServer implements BridgeControlNotifier, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(BridgeControlSocketServer.class);
    static final String CONTROL_TOKEN_NAME = "bridge-control.token";
    static final int PROTOCOL_VERSION = 1;
    static final int MAX_CLIENTS = 16;
    private static final int MAX_AUTH_LINE_BYTES = 1024;
    private static final int MAX_EVENT_BYTES = 1024;
    private static final Pattern EXTENSION_ID_PATTERN = Pattern.compile("^[a-p]{32}$");
    private static final Set<PosixFilePermission> OWNER_RW = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OWNER_RWX = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path socketPath;
    private final Path tokenPath;
    private final int bridgePort;
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final CopyOnWriteArrayList<ClientConnection> clients = new CopyOnWriteArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private ServerSocketChannel serverChannel;
    private Thread acceptThread;
    private byte[] controlTokenBytes;

    private static final class ClientConnection {
        final SocketChannel channel;
        final String extensionId;
        final Object writeLock = new Object();

        ClientConnection(SocketChannel channel, String extensionId) {
            this.channel = channel;
            this.extensionId = extensionId;
        }
    }

    @Autowired
    BridgeControlSocketServer(
            @Value("${retolab.desktop.bridge-socket:}") String rawSocketPath,
            @Value("${server.port:18741}") int bridgePort) {
        this.bridgePort = bridgePort;
        if (rawSocketPath == null || rawSocketPath.isBlank()) {
            this.socketPath = null;
            this.tokenPath = null;
            return;
        }
        this.socketPath = Path.of(rawSocketPath.strip());
        Path parent = this.socketPath.getParent();
        if (parent == null) {
            throw new IllegalStateException("La ruta del socket de control debe incluir directorio padre.");
        }
        this.tokenPath = parent.resolve(CONTROL_TOKEN_NAME);
        start();
    }

    boolean isActive() {
        return serverChannel != null && serverChannel.isOpen() && !closed.get();
    }

    Path socketPath() {
        return socketPath;
    }

    Path tokenPath() {
        return tokenPath;
    }

    int connectedClients() {
        return clients.size();
    }

    private void start() {
        try {
            Path parent = socketPath.getParent();
            if (Files.isSymbolicLink(parent)) {
                throw new IllegalStateException("Directorio de socket de control es un enlace simbólico.");
            }
            Files.createDirectories(parent);
            setPosixPermissions(parent, OWNER_RWX);

            if (Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(socketPath)) {
                    throw new IllegalStateException("La ruta del socket de control es un enlace simbólico.");
                }
                Files.delete(socketPath);
            }
            if (Files.exists(tokenPath, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(tokenPath)) {
                throw new IllegalStateException("La ruta del token de control es un enlace simbólico.");
            }

            byte[] rawToken = new byte[32];
            RANDOM.nextBytes(rawToken);
            String tokenHex = HexFormat.of().formatHex(rawToken);
            this.controlTokenBytes = tokenHex.getBytes(StandardCharsets.US_ASCII);
            writePrivateToken(tokenHex);

            ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
            server.bind(UnixDomainSocketAddress.of(socketPath));
            setPosixPermissions(socketPath, OWNER_RW);
            this.serverChannel = server;

            Thread thread = new Thread(this::acceptLoop, "algora-bridge-ctl-accept");
            thread.setDaemon(true);
            thread.start();
            this.acceptThread = thread;
        } catch (IOException ex) {
            cleanupFiles();
            throw new IllegalStateException("No se pudo iniciar el socket de control del puente.", ex);
        }
    }

    private void writePrivateToken(String tokenHex) throws IOException {
        Path tmp = tokenPath.getParent().resolve(CONTROL_TOKEN_NAME + ".tmp-" + UUID.randomUUID());
        try {
            try {
                Files.createFile(tmp, PosixFilePermissions.asFileAttribute(OWNER_RW));
            } catch (UnsupportedOperationException ex) {
                Files.createFile(tmp);
            }
            Files.writeString(tmp, tokenHex, StandardCharsets.US_ASCII,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
            setPosixPermissions(tmp, OWNER_RW);
            try {
                Files.move(tmp, tokenPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, tokenPath, StandardCopyOption.REPLACE_EXISTING);
            }
            setPosixPermissions(tokenPath, OWNER_RW);
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best effort.
            }
            throw ex;
        }
    }

    private static void setPosixPermissions(Path path, Set<PosixFilePermission> perms) throws IOException {
        try {
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException ignored) {
            // Sistemas de archivos no POSIX.
        }
    }

    private void acceptLoop() {
        while (!closed.get() && serverChannel != null && serverChannel.isOpen()) {
            SocketChannel client = null;
            try {
                client = serverChannel.accept();
                if (clients.size() >= MAX_CLIENTS) {
                    client.close();
                    continue;
                }
                SocketChannel accepted = client;
                Thread worker = new Thread(() -> handleClient(accepted), "algora-bridge-ctl-client");
                worker.setDaemon(true);
                worker.start();
            } catch (ClosedChannelException ex) {
                break;
            } catch (IOException ex) {
                closeQuietly(client);
                if (!closed.get()) {
                    LOG.warn("Error aceptando conexión de control del puente ({})", ex.getClass().getSimpleName());
                }
            }
        }
    }

    private void handleClient(SocketChannel channel) {
        ClientConnection registered = null;
        try {
            String authLine = readBoundedLine(channel, MAX_AUTH_LINE_BYTES, 5_000L);
            if (authLine == null) {
                return;
            }
            JsonNode auth = json.readTree(authLine);
            if (auth == null || !auth.isObject()
                    || !"AUTH".equals(auth.path("type").asText())
                    || auth.path("protocolVersion").asInt(-1) != PROTOCOL_VERSION) {
                sendLine(channel, errorLine("invalid_auth", "Autenticación inválida."));
                return;
            }
            String token = auth.path("token").asText("");
            String extId = auth.path("extensionId").asText("");
            byte[] provided = token.getBytes(StandardCharsets.US_ASCII);
            if (!EXTENSION_ID_PATTERN.matcher(extId).matches()
                    || controlTokenBytes == null
                    || !MessageDigest.isEqual(provided, controlTokenBytes)) {
                sendLine(channel, errorLine("unauthorized", "Token de control inválido."));
                return;
            }
            if (clients.size() >= MAX_CLIENTS) {
                sendLine(channel, errorLine("too_many_clients", "Demasiadas conexiones de control."));
                return;
            }
            registered = new ClientConnection(channel, extId);
            clients.add(registered);
            sendTo(registered, json.createObjectNode()
                    .put("type", "BRIDGE_READY")
                    .put("protocolVersion", PROTOCOL_VERSION)
                    .put("bridgePort", bridgePort)
                    .toString());

            while (!closed.get() && channel.isOpen()) {
                String line = readBoundedLine(channel, MAX_AUTH_LINE_BYTES, 0L);
                if (line == null) {
                    break;
                }
                JsonNode msg;
                try {
                    msg = json.readTree(line);
                } catch (IOException ex) {
                    break;
                }
                if (msg != null && msg.isObject() && "PING".equals(msg.path("type").asText())) {
                    String reqId = msg.path("requestId").asText("");
                    sendTo(registered, json.createObjectNode()
                            .put("type", "PONG")
                            .put("protocolVersion", PROTOCOL_VERSION)
                            .put("requestId", reqId)
                            .toString());
                }
            }
        } catch (IOException | RuntimeException ex) {
            if (!closed.get()) {
                LOG.debug("Cliente de control desconectado ({})", ex.getClass().getSimpleName());
            }
        } finally {
            if (registered != null) {
                clients.remove(registered);
            }
            closeQuietly(channel);
        }
    }

    private String readBoundedLine(SocketChannel channel, int maxBytes, long timeoutMs) throws IOException {
        // Polling simple sobre SocketChannel bloqueante no admite SO_RCVTIMEO en UnixDomainSocket en todas las JDK;
        // para timeout de AUTH se usa lectura no bloqueante con deadline acotado.
        boolean useNonBlocking = timeoutMs > 0;
        if (useNonBlocking) {
            channel.configureBlocking(false);
        }
        long deadline = timeoutMs > 0 ? System.nanoTime() + timeoutMs * 1_000_000L : 0L;
        ByteBuffer one = ByteBuffer.allocate(1);
        byte[] buf = new byte[maxBytes];
        int len = 0;
        try {
            while (!closed.get()) {
                one.clear();
                int n = channel.read(one);
                if (n < 0) {
                    return len == 0 ? null : new String(buf, 0, len, StandardCharsets.UTF_8);
                }
                if (n == 0) {
                    if (useNonBlocking && System.nanoTime() >= deadline) {
                        return null;
                    }
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    continue;
                }
                byte b = one.get(0);
                if (b == '\n') {
                    if (len > 0 && buf[len - 1] == '\r') len--;
                    return new String(buf, 0, len, StandardCharsets.UTF_8);
                }
                if (len >= maxBytes) {
                    return null;
                }
                buf[len++] = b;
            }
            return null;
        } finally {
            if (useNonBlocking && channel.isOpen()) {
                channel.configureBlocking(true);
            }
        }
    }

    @Override
    public void notifyWakePending(UUID intentId, int problemId) {
        if (!isActive() || intentId == null || problemId <= 0) return;
        broadcast(json.createObjectNode()
                .put("type", "WAKE_PENDING")
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("intentId", intentId.toString())
                .put("problemId", problemId)
                .toString());
    }

    @Override
    public void notifySessionRevoked(String reason) {
        if (!isActive()) return;
        String safeReason = (reason == null || reason.isBlank()) ? "revoked" : reason.strip();
        if (!safeReason.matches("^[A-Za-z0-9._:-]{1,80}$")) {
            safeReason = "revoked";
        }
        broadcast(json.createObjectNode()
                .put("type", "SESSION_REVOKED")
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("reason", safeReason)
                .toString());
    }

    @Override
    public void notifySessionExpired() {
        if (!isActive()) return;
        broadcast(json.createObjectNode()
                .put("type", "SESSION_EXPIRED")
                .put("protocolVersion", PROTOCOL_VERSION)
                .toString());
    }

    private void broadcast(String payload) {
        for (ClientConnection client : clients) {
            if (!sendTo(client, payload)) {
                clients.remove(client);
                closeQuietly(client.channel);
            }
        }
    }

    private boolean sendTo(ClientConnection client, String payload) {
        synchronized (client.writeLock) {
            return sendLine(client.channel, payload);
        }
    }

    private boolean sendLine(SocketChannel channel, String payload) {
        byte[] bytes = (payload + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_EVENT_BYTES) {
            return false;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        try {
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    private String errorLine(String code, String message) {
        return json.createObjectNode()
                .put("type", "ERROR")
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("code", code)
                .put("message", message)
                .toString();
    }

    private static void closeQuietly(SocketChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // Best effort.
            }
        }
    }

    private void cleanupFiles() {
        if (socketPath != null) {
            try {
                if (!Files.isSymbolicLink(socketPath)) Files.deleteIfExists(socketPath);
            } catch (IOException ignored) {
                // Best effort.
            }
        }
        if (tokenPath != null) {
            try {
                if (!Files.isSymbolicLink(tokenPath)) Files.deleteIfExists(tokenPath);
            } catch (IOException ignored) {
                // Best effort.
            }
        }
    }

    @PreDestroy
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (ClientConnection client : clients) {
            closeQuietly(client.channel);
        }
        clients.clear();
        if (serverChannel != null) {
            try {
                serverChannel.close();
            } catch (IOException ignored) {
                // Best effort.
            }
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
        }
        cleanupFiles();
    }
}
