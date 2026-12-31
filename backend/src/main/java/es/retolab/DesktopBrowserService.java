package es.retolab;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Detección, clasificación y selección explícita del navegador personal externo.
 * No lee cookies, historial, marcadores ni perfiles privados de ningún navegador.
 */
@Service
class DesktopBrowserService {
    private static final Logger LOG = LoggerFactory.getLogger(DesktopBrowserService.class);
    static final String CONFIG_FILE_NAME = "desktop-browser.json";
    private static final int MAX_CONFIG_BYTES = 8192;
    private static final Set<PosixFilePermission> OWNER_RW = PosixFilePermissions.fromString("rw-------");
    private static final List<String> TRUSTED_LINUX_DIRS = List.of(
            "/usr/bin", "/usr/local/bin", "/opt", "/snap/bin", "/var/lib/flatpak/exports/bin");

    enum BrowserTier { CERTIFIED, COMPATIBLE, EXPERIMENTAL, UNSUPPORTED }

    enum BrowserFamily { CHROMIUM, GECKO }

    record BrowserSpec(String id, String label, BrowserFamily family, BrowserTier tier,
                       List<String> linuxBinaries, String extensionsPage, String storeUrl,
                       String installNote) {}

    record BrowserInfo(String id, String label, String family, String tier,
                       boolean available, String executable, boolean isDefault,
                       boolean supportsExtension, String extensionsPage, String storeUrl,
                       String installNote) {}

    record BrowserCatalogResponse(List<BrowserInfo> browsers,
                                  String selectedBrowserId,
                                  String selectedExecutable,
                                  boolean selectedMissing,
                                  String defaultBrowserId,
                                  boolean wizardCompleted,
                                  boolean wizardSkipped,
                                  OffsetDateTime updatedAt) {}

    record SelectBrowserResult(BrowserCatalogResponse catalog, boolean revokedPreviousSession) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    record PersistedState(String browserId, String executable, boolean wizardCompleted,
                          boolean wizardSkipped, String updatedAt) {}

    @FunctionalInterface
    interface ExecutableProbe {
        Optional<String> find(BrowserSpec spec);
    }

    @FunctionalInterface
    interface SystemDefaultProbe {
        Optional<String> detectDefaultId();
    }

    private static final List<BrowserSpec> SPECS = List.of(
            new BrowserSpec("brave", "Brave", BrowserFamily.CHROMIUM, BrowserTier.CERTIFIED,
                    List.of("brave-browser"), "brave://extensions", "https://chromewebstore.google.com/",
                    "Carga Algora Judge Bridge desde brave://extensions en modo desarrollador (o mediante el paquete oficial)."),
            new BrowserSpec("chrome", "Google Chrome", BrowserFamily.CHROMIUM, BrowserTier.CERTIFIED,
                    List.of("google-chrome", "google-chrome-stable"), "chrome://extensions", "https://chromewebstore.google.com/",
                    "Carga Algora Judge Bridge desde chrome://extensions en modo desarrollador (o mediante el paquete oficial)."),
            new BrowserSpec("chromium", "Chromium", BrowserFamily.CHROMIUM, BrowserTier.CERTIFIED,
                    List.of("chromium", "chromium-browser"), "chrome://extensions", "https://chromewebstore.google.com/",
                    "Carga Algora Judge Bridge desde chrome://extensions en modo desarrollador (o mediante el paquete oficial)."),
            new BrowserSpec("edge", "Microsoft Edge", BrowserFamily.CHROMIUM, BrowserTier.COMPATIBLE,
                    List.of("microsoft-edge", "microsoft-edge-stable"), "edge://extensions", "https://chromewebstore.google.com/",
                    "Compatible con extensiones MV3; aún pendiente de certificación completa en plataforma."),
            new BrowserSpec("vivaldi", "Vivaldi", BrowserFamily.CHROMIUM, BrowserTier.EXPERIMENTAL,
                    List.of("vivaldi", "vivaldi-stable"), "vivaldi://extensions", "https://chromewebstore.google.com/",
                    "Soporte experimental con MV3. Verifica manualmente el comportamiento antes de depender de él."),
            new BrowserSpec("opera", "Opera", BrowserFamily.CHROMIUM, BrowserTier.EXPERIMENTAL,
                    List.of("opera"), "opera://extensions", "https://chromewebstore.google.com/",
                    "Soporte experimental con MV3. Verifica manualmente el comportamiento antes de depender de él."),
            new BrowserSpec("firefox", "Firefox", BrowserFamily.GECKO, BrowserTier.EXPERIMENTAL,
                    List.of("firefox"), "about:debugging#/runtime/this-firefox", "https://addons.mozilla.org/",
                    "Soporte experimental WebExtensions Gecko; no certificado aún para G2-A++."));

    private static final Map<String, BrowserSpec> SPEC_BY_ID;

    static {
        Map<String, BrowserSpec> map = new LinkedHashMap<>();
        for (BrowserSpec spec : SPECS) {
            map.put(spec.id(), spec);
        }
        SPEC_BY_ID = Map.copyOf(map);
    }

    private final Db db;
    private final JudgeBridgeSecurity bridgeSecurity;
    private final Path configDir;
    private final ExecutableProbe executableProbe;
    private final SystemDefaultProbe defaultProbe;
    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Object lock = new Object();

    private String selectedBrowserId;
    private String selectedExecutable;
    private boolean wizardCompleted;
    private boolean wizardSkipped;
    private OffsetDateTime updatedAt;

    @Autowired
    DesktopBrowserService(Db db,
                          JudgeBridgeSecurity bridgeSecurity,
                          @Value("${retolab.desktop.config-dir:}") String rawConfigDir) {
        this(db, bridgeSecurity,
                rawConfigDir == null || rawConfigDir.isBlank() ? null : Path.of(rawConfigDir.strip()),
                DesktopBrowserService::probeExecutableOnSystem,
                DesktopBrowserService::probeDefaultBrowserOnSystem,
                Clock.systemUTC());
    }

    DesktopBrowserService(JudgeBridgeSecurity bridgeSecurity,
                          Path configDir,
                          ExecutableProbe executableProbe,
                          SystemDefaultProbe defaultProbe,
                          Clock clock) {
        this(null, bridgeSecurity, configDir, executableProbe, defaultProbe, clock);
    }

    DesktopBrowserService(Db db,
                          JudgeBridgeSecurity bridgeSecurity,
                          Path configDir,
                          ExecutableProbe executableProbe,
                          SystemDefaultProbe defaultProbe,
                          Clock clock) {
        this.db = db;
        this.bridgeSecurity = bridgeSecurity;
        this.configDir = configDir;
        this.executableProbe = executableProbe;
        this.defaultProbe = defaultProbe;
        this.clock = clock;
        loadPersistedState();
    }

    BrowserCatalogResponse listBrowsers() {
        synchronized (lock) {
            return buildCatalogLocked();
        }
    }

    SelectBrowserResult selectBrowser(UUID workspaceGeneration, String rawBrowserId) {
        if (db != null) {
            db.write(workspaceGeneration, () -> null);
        }
        String normalized = rawBrowserId == null ? null : rawBrowserId.strip().toLowerCase(Locale.ROOT);
        if (normalized != null && normalized.isEmpty()) {
            normalized = null;
        }
        BrowserSpec spec = null;
        if (normalized != null) {
            spec = SPEC_BY_ID.get(normalized);
            if (spec == null) {
                throw Api.invalid("El navegador indicado no es compatible con Algora Desktop.");
            }
        }
        Optional<String> foundExecutable = spec == null ? Optional.empty() : safeProbe(spec);
        if (spec != null && foundExecutable.isEmpty()) {
            throw Api.conflict("El navegador «" + spec.label() + "» no está instalado en este equipo.");
        }

        boolean hadPreviousSelection;
        boolean changed;
        String previousId;
        String previousExecutable;
        OffsetDateTime previousUpdatedAt;
        synchronized (lock) {
            previousId = this.selectedBrowserId;
            previousExecutable = this.selectedExecutable;
            previousUpdatedAt = this.updatedAt;
            hadPreviousSelection = previousId != null;
            changed = !java.util.Objects.equals(previousId, normalized);
        }

        // Revocar ANTES de persistir el nuevo navegador: si la revocación falla (p. ej. 409 por reset),
        // ni la memoria ni el disco quedan actualizados a un navegador distinto.
        boolean revoked = false;
        JudgeBridgeSecurity.BridgeStatus currentBridge = bridgeSecurity.status();
        boolean hadActiveSession = currentBridge != null && currentBridge.paired();
        if (changed && workspaceGeneration != null && (hadPreviousSelection || hadActiveSession)) {
            bridgeSecurity.revoke(workspaceGeneration);
            revoked = true;
        }

        synchronized (lock) {
            this.selectedBrowserId = normalized;
            this.selectedExecutable = foundExecutable.orElse(null);
            this.updatedAt = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            try {
                persistStateLocked();
            } catch (RuntimeException ex) {
                this.selectedBrowserId = previousId;
                this.selectedExecutable = previousExecutable;
                this.updatedAt = previousUpdatedAt;
                throw ex;
            }
            return new SelectBrowserResult(buildCatalogLocked(), revoked);
        }
    }

    BrowserCatalogResponse updateWizard(boolean completed, boolean skipped) {
        return updateWizard(null, completed, skipped);
    }

    BrowserCatalogResponse updateWizard(UUID workspaceGeneration, boolean completed, boolean skipped) {
        if (db != null) {
            db.write(workspaceGeneration, () -> null);
        }
        synchronized (lock) {
            this.wizardCompleted = completed;
            this.wizardSkipped = skipped && !completed;
            this.updatedAt = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            persistStateLocked();
            return buildCatalogLocked();
        }
    }

    private BrowserCatalogResponse buildCatalogLocked() {
        String defaultId = safeDefaultId().orElse(null);
        List<BrowserInfo> items = new ArrayList<>(SPECS.size());
        String resolvedSelectedExe = null;
        boolean selectedFound = false;

        for (BrowserSpec spec : SPECS) {
            Optional<String> exe = safeProbe(spec);
            boolean available = exe.isPresent();
            if (spec.id().equals(selectedBrowserId) && available) {
                selectedFound = true;
                resolvedSelectedExe = exe.get();
            }
            items.add(new BrowserInfo(
                    spec.id(),
                    spec.label(),
                    spec.family().name(),
                    spec.tier().name(),
                    available,
                    exe.orElse(null),
                    spec.id().equals(defaultId),
                    true,
                    spec.extensionsPage(),
                    spec.storeUrl(),
                    spec.installNote()));
        }

        boolean selectedMissing = selectedBrowserId != null && !selectedFound;
        return new BrowserCatalogResponse(
                List.copyOf(items),
                selectedBrowserId,
                selectedMissing ? null : resolvedSelectedExe,
                selectedMissing,
                defaultId,
                wizardCompleted,
                wizardSkipped,
                updatedAt);
    }

    private Optional<String> safeProbe(BrowserSpec spec) {
        try {
            Optional<String> res = executableProbe.find(spec);
            if (res == null || res.isEmpty()) return Optional.empty();
            String value = res.get().strip();
            if (value.isEmpty() || value.indexOf('\0') >= 0) return Optional.empty();
            return Optional.of(value);
        } catch (RuntimeException ex) {
            LOG.warn("Error comprobando disponibilidad del navegador {}", spec.id());
            return Optional.empty();
        }
    }

    private Optional<String> safeDefaultId() {
        try {
            Optional<String> res = defaultProbe.detectDefaultId();
            if (res == null || res.isEmpty()) return Optional.empty();
            String id = res.get().strip().toLowerCase(Locale.ROOT);
            return SPEC_BY_ID.containsKey(id) ? Optional.of(id) : Optional.empty();
        } catch (RuntimeException ex) {
            LOG.warn("No se pudo detectar el navegador predeterminado del sistema");
            return Optional.empty();
        }
    }

    private void loadPersistedState() {
        if (configDir == null) return;
        Path file = configDir.resolve(CONFIG_FILE_NAME);
        try {
            if (!Files.exists(configDir, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(configDir)
                    || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(file)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            if (!hasSafePrivatePosixAttributes(file)) {
                LOG.warn("Se ignoró {} por permisos o enlaces no privados", CONFIG_FILE_NAME);
                return;
            }
            byte[] bytes = readBoundedNoFollow(file);
            if (bytes == null) {
                LOG.warn("Se ignoró {} por tamaño fuera de límite", CONFIG_FILE_NAME);
                return;
            }
            PersistedState state = json.readValue(new String(bytes, StandardCharsets.UTF_8), PersistedState.class);
            if (state == null) return;
            String id = state.browserId() == null ? null : state.browserId().strip().toLowerCase(Locale.ROOT);
            if (id != null && !id.isEmpty() && SPEC_BY_ID.containsKey(id)) {
                this.selectedBrowserId = id;
                this.selectedExecutable = sanitizeStoredExecutable(id, state.executable());
            }
            this.wizardCompleted = state.wizardCompleted();
            this.wizardSkipped = state.wizardSkipped() && !state.wizardCompleted();
            if (state.updatedAt() != null && !state.updatedAt().isBlank()) {
                this.updatedAt = OffsetDateTime.parse(state.updatedAt());
            }
        } catch (IOException | RuntimeException ex) {
            LOG.warn("No se pudo leer {} ({}): se inicia con valores vacíos", CONFIG_FILE_NAME, ex.getClass().getSimpleName());
        }
    }

    private static boolean hasSafePrivatePosixAttributes(Path file) {
        try {
            PosixFileAttributes attrs = Files.readAttributes(file, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) return false;
            Set<PosixFilePermission> perms = attrs.permissions();
            if (perms.contains(PosixFilePermission.GROUP_READ)
                    || perms.contains(PosixFilePermission.GROUP_WRITE)
                    || perms.contains(PosixFilePermission.GROUP_EXECUTE)
                    || perms.contains(PosixFilePermission.OTHERS_READ)
                    || perms.contains(PosixFilePermission.OTHERS_WRITE)
                    || perms.contains(PosixFilePermission.OTHERS_EXECUTE)) {
                return false;
            }
            Object nlink = Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
            if (nlink instanceof Number n && n.intValue() != 1) {
                return false;
            }
            return true;
        } catch (UnsupportedOperationException ex) {
            return true;
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        }
    }

    private static byte[] readBoundedNoFollow(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size <= 0 || size > MAX_CONFIG_BYTES) return null;
            ByteBuffer buf = ByteBuffer.allocate(MAX_CONFIG_BYTES + 1);
            while (buf.hasRemaining()) {
                int read = channel.read(buf);
                if (read < 0) break;
            }
            if (buf.position() > MAX_CONFIG_BYTES) return null;
            byte[] out = new byte[buf.position()];
            buf.flip();
            buf.get(out);
            return out;
        }
    }

    private String sanitizeStoredExecutable(String browserId, String executable) {
        if (executable == null || executable.isBlank()) return null;
        String trimmed = executable.strip();
        if (trimmed.indexOf('\0') >= 0) return null;
        for (String seg : trimmed.split("[/\\\\]")) {
            if (".".equals(seg) || "..".equals(seg)) return null;
        }
        BrowserSpec spec = SPEC_BY_ID.get(browserId);
        if (spec == null) return null;
        Path path = Path.of(trimmed);
        if (!path.isAbsolute()) return null;
        boolean trusted = TRUSTED_LINUX_DIRS.stream().anyMatch(dir -> path.startsWith(Path.of(dir)));
        if (!trusted) return null;
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (!spec.linuxBinaries().contains(name)) return null;
        return trimmed;
    }

    private void persistStateLocked() {
        if (configDir == null) return;
        try {
            if (Files.isSymbolicLink(configDir)) {
                throw new Api(500, "config_insegura", "El directorio de configuración no es seguro.");
            }
            Files.createDirectories(configDir);
            applyOwnerOnlyDir(configDir);
            Path target = configDir.resolve(CONFIG_FILE_NAME);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(target)) {
                throw new Api(500, "config_insegura", "El archivo de configuración de navegador no es seguro.");
            }
            PersistedState payload = new PersistedState(
                    selectedBrowserId,
                    selectedExecutable,
                    wizardCompleted,
                    wizardSkipped,
                    updatedAt == null ? null : updatedAt.toString());
            byte[] encoded = json.writeValueAsBytes(payload);
            Path tmp = configDir.resolve(CONFIG_FILE_NAME + ".tmp-" + UUID.randomUUID());
            try {
                createPrivateTempFile(tmp);
                Files.write(tmp, encoded, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                applyOwnerOnlyFile(tmp);
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                applyOwnerOnlyFile(target);
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
                throw ex;
            }
        } catch (IOException ex) {
            throw new Api(500, "config_escritura", "No se pudo guardar la preferencia de navegador.");
        }
    }

    private static void createPrivateTempFile(Path tmp) throws IOException {
        try {
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(OWNER_RW));
        } catch (UnsupportedOperationException ex) {
            Files.createFile(tmp);
        }
    }

    private static void applyOwnerOnlyDir(Path dir) throws IOException {
        try {
            Files.setPosixFilePermissions(dir, EnumSet.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException ignored) {
            // Sistemas de archivos no POSIX.
        }
    }

    private static void applyOwnerOnlyFile(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, OWNER_RW);
        } catch (UnsupportedOperationException ignored) {
            // Sistemas de archivos no POSIX.
        }
    }

    static Optional<String> probeExecutableOnSystem(BrowserSpec spec) {
        for (String bin : spec.linuxBinaries()) {
            for (String dir : TRUSTED_LINUX_DIRS) {
                Path candidate = Path.of(dir, bin);
                if (Files.isExecutable(candidate) && Files.isRegularFile(candidate)) {
                    return Optional.of(candidate.toString());
                }
            }
        }
        return Optional.empty();
    }

    static Optional<String> mapDesktopEntryToBrowserId(String desktopEntry) {
        if (desktopEntry == null || desktopEntry.isBlank()) return Optional.empty();
        String lower = desktopEntry.strip().toLowerCase(Locale.ROOT);
        if (lower.contains("brave")) return Optional.of("brave");
        if (lower.contains("google-chrome") || lower.contains("google.chrome") || lower.equals("chrome.desktop")) {
            return Optional.of("chrome");
        }
        if (lower.contains("chromium")) return Optional.of("chromium");
        if (lower.contains("microsoft-edge") || lower.contains("msedge")) return Optional.of("edge");
        if (lower.contains("vivaldi")) return Optional.of("vivaldi");
        if (lower.contains("opera")) return Optional.of("opera");
        if (lower.contains("firefox")) return Optional.of("firefox");
        return Optional.empty();
    }

    private static Optional<String> probeDefaultBrowserOnSystem() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("linux")) return Optional.empty();
        try {
            Process proc = new ProcessBuilder("xdg-settings", "get", "default-web-browser")
                    .redirectErrorStream(true)
                    .start();
            if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return Optional.empty();
            }
            if (proc.exitValue() != 0) return Optional.empty();
            String output;
            try (InputStream in = proc.getInputStream()) {
                output = new String(in.readNBytes(256), StandardCharsets.UTF_8).strip();
            }
            return mapDesktopEntryToBrowserId(output);
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
