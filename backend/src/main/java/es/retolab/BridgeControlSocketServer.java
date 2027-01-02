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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import jdk.net.ExtendedSocketOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Servidor de socket de dominio Unix (0600) para el plano de control bidireccional
 * hacia `algora-bridge-host`. No expone puertos TCP adicionales, limita conexiones
 * pre-auth + post-auth, comprueba UID, token aleatorio `0600` e identidad autorizada
 * y despacha eventos de forma asíncrona sin bloquear hilos HTTP.
 */
@Component
class BridgeControlSocketServer implements BridgeControlNotifier, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(BridgeControlSocketServer.class);
    static final String CONTROL_TOKEN_NAME = "bridge-control.token";
    static final int PROTOCOL_VERSION = 1;
    static final int MAX_CLIENTS = 16;
    private static final int MAX_AUTH_LINE_BYTES = 1024;
    private static final int MAX_EVENT_BYTES = 1024;
    private static final long WRITE_DEADLINE_NS = 150_000_000L;
    private static final Pattern EXTENSION_ID_PATTERN = Pattern.compile("^[a-p]{32}$");
    private static final Pattern REQUEST_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{0,64}$");
    private static final Set<PosixFilePermission> OWNER_RW = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OWNER_RWX = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path socketPath;
    private final Path tokenPath;
    private final int bridgePort;
    // Resolución diferida: JudgeBridgeSecurity recibe este servidor como notificador.
    private final ObjectFactory<JudgeBridgeSecurity> security;
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final CopyOnWriteArrayList<ClientConnection> clients = new CopyOnWriteArrayList<>();
    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private ExecutorService broadcastExecutor;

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
            @Value("${server.port:18741}") int bridgePort,
            ObjectFactory<JudgeBridgeSecurity> security) {
        this.bridgePort = bridgePort;
        this.security = security;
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

    int activeConnections() {
        return activeConnections.get();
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

            this.broadcastExecutor = new ThreadPoolExecutor(
                    1,
                    1,
                    0L,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(128),
                    r -> {
                        Thread t = new Thread(r, "algora-bridge-ctl-broadcast");
                        t.setDaemon(true);
                        return t;
                    },
                    (r, executor) -> {
                        if (executor.isShutdown()) {
                            return;
                        }
                        if (r instanceof BroadcastTask bt && bt.critical()) {
                            var queue = executor.getQueue();
                            BroadcastTask evict = null;
                            for (Runnable queued : queue) {
                                if (queued instanceof BroadcastTask qt && !qt.critical()) {
                                    evict = qt;
                                    break;
                                }
                            }
                            if (evict != null) {
                                queue.remove(evict);
                            } else {
                                queue.poll();
                            }
                            queue.offer(r);
                        }
                        // Non-critical events (WAKE_PENDING) are dropped when full so
                        // queued SESSION_REVOKED / SESSION_EXPIRED events are never evicted.
                    });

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

    private static boolean hasValidProtocolVersion(JsonNode node) {
        if (node == null) return false;
        JsonNode ver = node.get("protocolVersion");
        return ver != null && ver.isIntegralNumber() && ver.canConvertToInt() && ver.intValue() == PROTOCOL_VERSION;
    }

    private void acceptLoop() {
        while (!closed.get() && serverChannel != null && serverChannel.isOpen()) {
            SocketChannel client = null;
            boolean slotAcquired = false;
            try {
                client = serverChannel.accept();
                // Limitar conexiones pre-auth + post-auth de forma atómica antes de crear el hilo.
                if (activeConnections.incrementAndGet() > MAX_CLIENTS) {
                    activeConnections.decrementAndGet();
                    closeQuietly(client);
                    continue;
                }
                slotAcquired = true;
                SocketChannel accepted = client;
                Thread worker = new Thread(() -> handleClient(accepted), "algora-bridge-ctl-client");
                worker.setDaemon(true);
                worker.start();
            } catch (ClosedChannelException ex) {
                if (slotAcquired) activeConnections.decrementAndGet();
                break;
            } catch (IOException | RuntimeException ex) {
                if (slotAcquired) activeConnections.decrementAndGet();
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
            // El JDK compara los principales Unix por UID. En Linux procfs expone el
            // propietario del proceso; si falta la credencial o falla la consulta, cerrar.
            var peer = channel.getOption(ExtendedSocketOptions.SO_PEERCRED);
            var owner = "Linux".equals(System.getProperty("os.name"))
                    ? Files.getOwner(Path.of("/proc/self"))
                    : Files.getOwner(socketPath, LinkOption.NOFOLLOW_LINKS);
            if (peer == null || !owner.equals(peer.user())) {
                return;
            }
            channel.configureBlocking(false);
            String authLine = readBoundedLine(channel, MAX_AUTH_LINE_BYTES, 5_000L);
            if (authLine == null) {
                return;
            }
            JsonNode auth = json.readTree(authLine);
            if (auth == null || !auth.isObject() || auth.size() != 4
                    || !"AUTH".equals(auth.path("type").textValue())
                    || !auth.path("token").isTextual()
                    || !auth.path("extensionId").isTextual()
                    || !hasValidProtocolVersion(auth)) {
                sendLineNonBlocking(channel, errorLine("invalid_auth", "Autenticación inválida."));
                return;
            }
            String token = auth.get("token").textValue();
            String extId = auth.get("extensionId").textValue();
            byte[] provided = token.getBytes(StandardCharsets.US_ASCII);
            if (!EXTENSION_ID_PATTERN.matcher(extId).matches()
                    || controlTokenBytes == null
                    || !MessageDigest.isEqual(provided, controlTokenBytes)) {
                sendLineNonBlocking(channel, errorLine("unauthorized", "Control no autorizado."));
                return;
            }
            // Desktop autoriza una sola extensión; AUTH no crea ni renueva sesiones.
            JudgeBridgeSecurity bridge = security.getObject();
            Set<String> allowed = bridge.allowedExtensionIds();
            if (allowed.size() != 1 || !allowed.contains(extId) || !bridge.isEnabled()) {
                sendLineNonBlocking(channel, errorLine("unauthorized", "Control no autorizado."));
                return;
            }
            registered = new ClientConnection(channel, extId);
            // El host exige BRIDGE_READY antes de cualquier difusión concurrente.
            synchronized (registered.writeLock) {
                clients.add(registered);
                if (!sendLineNonBlocking(channel, json.createObjectNode()
                        .put("type", "BRIDGE_READY")
                        .put("protocolVersion", PROTOCOL_VERSION)
                        .put("bridgePort", bridgePort)
                        .toString())) {
                    return;
                }
            }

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
                if (msg != null && msg.isObject()
                        && "PING".equals(msg.path("type").asText())
                        && hasValidProtocolVersion(msg)) {
                    JsonNode reqNode = msg.get("requestId");
                    String reqId = reqNode == null ? "" : (reqNode.isTextual() ? reqNode.asText() : null);
                    if (reqId == null || !REQUEST_ID_PATTERN.matcher(reqId).matches()) {
                        sendTo(registered, errorLine("invalid_ping", "Identificador de solicitud inválido."));
                        break;
                    }
                    if (!sendTo(registered, json.createObjectNode()
                            .put("type", "PONG")
                            .put("protocolVersion", PROTOCOL_VERSION)
                            .put("requestId", reqId)
                            .toString())) {
                        break;
                    }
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
            activeConnections.decrementAndGet();
        }
    }

    private String readBoundedLine(SocketChannel channel, int maxBytes, long timeoutMs) throws IOException {
        long deadline = timeoutMs > 0 ? System.nanoTime() + timeoutMs * 1_000_000L : 0L;
        ByteBuffer one = ByteBuffer.allocate(1);
        byte[] buf = new byte[maxBytes];
        int len = 0;
        while (!closed.get()) {
            one.clear();
            int n = channel.read(one);
            if (n < 0) {
                return null; // Una trama NDJSON sin terminador está incompleta.
            }
            if (n == 0) {
                if (timeoutMs > 0 && System.nanoTime() >= deadline) {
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
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buf, 0, len)).toString();
            }
            if (len >= maxBytes) {
                return null;
            }
            buf[len++] = b;
        }
        return null;
    }

    private record BroadcastTask(boolean critical, Runnable action) implements Runnable {
        @Override
        public void run() {
            action.run();
        }
    }

    @Override
    public void notifyWakePending(UUID intentId, int problemId) {
        if (!isActive() || intentId == null || problemId <= 0) return;
        enqueueBroadcast(json.createObjectNode()
                .put("type", "WAKE_PENDING")
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("intentId", intentId.toString())
                .put("problemId", problemId)
                .toString(), false);
    }

    @Override
    public void notifySessionRevoked(String reason) {
        if (!isActive()) return;
        String safeReason = (reason == null || reason.isBlank()) ? "revoked" : reason.strip();
        if (!safeReason.matches("^[A-Za-z0-9._:-]{1,80}$")) {
            safeReason = "revoked";
        }
        enqueueBroadcast(json.createObjectNode()
                .put("type", "SESSION_REVOKED")
                .put("protocolVersion", PROTOCOL_VERSION)
                .put("reason", safeReason)
                .toString(), true);
    }

    @Override
    public void notifySessionExpired() {
        if (!isActive()) return;
        enqueueBroadcast(json.createObjectNode()
                .put("type", "SESSION_EXPIRED")
                .put("protocolVersion", PROTOCOL_VERSION)
                .toString(), true);
    }

    private void enqueueBroadcast(String payload, boolean critical) {
        ExecutorService exec = this.broadcastExecutor;
        if (exec == null || exec.isShutdown() || closed.get()) return;
        exec.execute(new BroadcastTask(critical, () -> broadcastNow(payload)));
    }

    private void broadcastNow(String payload) {
        for (ClientConnection client : clients) {
            if (!sendTo(client, payload)) {
                clients.remove(client);
                closeQuietly(client.channel);
            }
        }
    }

    private boolean sendTo(ClientConnection client, String payload) {
        synchronized (client.writeLock) {
            return sendLineNonBlocking(client.channel, payload);
        }
    }

    private boolean sendLineNonBlocking(SocketChannel channel, String payload) {
        byte[] bytes = (payload + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_EVENT_BYTES) {
            return false;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        long deadline = System.nanoTime() + WRITE_DEADLINE_NS;
        try {
            while (buf.hasRemaining()) {
                int written = channel.write(buf);
                if (written == 0) {
                    if (System.nanoTime() >= deadline) {
                        return false;
                    }
                    try {
                        Thread.sleep(2);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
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
        ExecutorService exec = this.broadcastExecutor;
        if (exec != null) {
            exec.shutdownNow();
        }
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
        Thread thread = this.acceptThread;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        cleanupFiles();
    }
}
