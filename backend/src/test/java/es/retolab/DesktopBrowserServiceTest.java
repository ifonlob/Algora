package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

class DesktopBrowserServiceTest {

    @TempDir
    Path tempDir;

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void classifiesAllSevenBrowsersAndReportsNoAvailableWhenOfflineWithoutBrowsers() {
        JudgeBridgeSecurity bridge = Mockito.mock(JudgeBridgeSecurity.class);
        DesktopBrowserService service = new DesktopBrowserService(
                bridge, tempDir, spec -> Optional.empty(), Optional::empty, FIXED);

        var catalog = service.listBrowsers();
        assertThat(catalog.browsers()).hasSize(7);
        assertThat(catalog.selectedBrowserId()).isNull();
        assertThat(catalog.selectedMissing()).isFalse();
        assertThat(catalog.wizardCompleted()).isFalse();
        assertThat(catalog.wizardSkipped()).isFalse();

        Map<String, String> tiers = catalog.browsers().stream()
                .collect(java.util.stream.Collectors.toMap(
                        DesktopBrowserService.BrowserInfo::id,
                        DesktopBrowserService.BrowserInfo::tier));
        assertThat(tiers).containsEntry("brave", "CERTIFIED")
                .containsEntry("chrome", "CERTIFIED")
                .containsEntry("chromium", "CERTIFIED")
                .containsEntry("edge", "COMPATIBLE")
                .containsEntry("vivaldi", "EXPERIMENTAL")
                .containsEntry("opera", "EXPERIMENTAL")
                .containsEntry("firefox", "EXPERIMENTAL");
        assertThat(catalog.browsers()).allSatisfy(b -> assertThat(b.available()).isFalse());
        Map<String, Boolean> extSupport = catalog.browsers().stream()
                .collect(java.util.stream.Collectors.toMap(
                        DesktopBrowserService.BrowserInfo::id,
                        DesktopBrowserService.BrowserInfo::supportsExtension));
        assertThat(extSupport).containsEntry("brave", true)
                .containsEntry("chrome", true)
                .containsEntry("chromium", true)
                .containsEntry("edge", true)
                .containsEntry("vivaldi", true)
                .containsEntry("opera", true)
                .containsEntry("firefox", false);
    }

    @Test
    void selectPersistsPrivatelyRevokesPreviousSessionAndDetectsSelectedMissingWithoutFallback() throws Exception {
        JudgeBridgeSecurity bridge = Mockito.mock(JudgeBridgeSecurity.class);
        UUID ws = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicBoolean braveInstalled = new java.util.concurrent.atomic.AtomicBoolean(true);

        DesktopBrowserService.ExecutableProbe probe = spec -> switch (spec.id()) {
            case "brave" -> braveInstalled.get() ? Optional.of("/usr/bin/brave-browser") : Optional.empty();
            case "chrome" -> Optional.of("/usr/bin/google-chrome");
            default -> Optional.empty();
        };

        DesktopBrowserService service = new DesktopBrowserService(
                bridge, tempDir, probe, () -> Optional.of("brave"), FIXED);

        // Seleccionar un navegador desconocido falla con 400
        assertThatThrownBy(() -> service.selectBrowser(ws, "tor-browser"))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(400);

        // Seleccionar un navegador no instalado falla con 409
        assertThatThrownBy(() -> service.selectBrowser(ws, "firefox"))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(409);

        // Primera selección sin sesión activa NO revoca ni bloquea auto-emparejamiento
        var first = service.selectBrowser(ws, "brave");
        assertThat(first.revokedPreviousSession()).isFalse();
        assertThat(first.catalog().selectedBrowserId()).isEqualTo("brave");
        assertThat(first.catalog().selectedExecutable()).isEqualTo("/usr/bin/brave-browser");
        assertThat(first.catalog().selectedMissing()).isFalse();
        assertThat(first.catalog().defaultBrowserId()).isEqualTo("brave");
        Mockito.verify(bridge, Mockito.never()).revoke(ws);

        Path cfg = tempDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME);
        assertThat(cfg).exists();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(cfg))).isEqualTo("rw-------");

        // Re-seleccionar el mismo navegador no revoca
        Mockito.clearInvocations(bridge);
        var same = service.selectBrowser(ws, "brave");
        assertThat(same.revokedPreviousSession()).isFalse();
        Mockito.verify(bridge, Mockito.never()).revoke(ws);

        // Si Brave desaparece, selectedMissing=true y NO sustituye silenciosamente por Chrome
        braveInstalled.set(false);
        var reloaded = new DesktopBrowserService(bridge, tempDir, probe, () -> Optional.of("chrome"), FIXED);
        var cat = reloaded.listBrowsers();
        assertThat(cat.selectedBrowserId()).isEqualTo("brave");
        assertThat(cat.selectedExecutable()).isNull();
        assertThat(cat.selectedMissing()).isTrue();

        // Cambiar a Chrome revoca la sesión previa
        var switched = reloaded.selectBrowser(ws, "chrome");
        assertThat(switched.revokedPreviousSession()).isTrue();
        assertThat(switched.catalog().selectedBrowserId()).isEqualTo("chrome");
        assertThat(switched.catalog().selectedMissing()).isFalse();
        Mockito.verify(bridge).revoke(ws);

        // Limpiar selección revoca de nuevo
        Mockito.clearInvocations(bridge);
        var cleared = reloaded.selectBrowser(ws, null);
        assertThat(cleared.revokedPreviousSession()).isTrue();
        assertThat(cleared.catalog().selectedBrowserId()).isNull();
        Mockito.verify(bridge).revoke(ws);

        // Primera selección CON sesión activa previa (p. ej. tras migración) sí revoca
        Mockito.clearInvocations(bridge);
        Mockito.when(bridge.status()).thenReturn(new JudgeBridgeSecurity.BridgeStatus(
                true, true, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", null, null, null, java.util.Set.of(), null, false, false, false, false));
        var migrated = reloaded.selectBrowser(ws, "chrome");
        assertThat(migrated.revokedPreviousSession()).isTrue();
        Mockito.verify(bridge).revoke(ws);
    }

    @Test
    void wizardStatePersistsAndCorruptOrSymlinkConfigFailsClosed() throws Exception {
        JudgeBridgeSecurity bridge = Mockito.mock(JudgeBridgeSecurity.class);
        DesktopBrowserService service = new DesktopBrowserService(
                bridge, tempDir, spec -> Optional.empty(), Optional::empty, FIXED);

        var skipped = service.updateWizard(false, true);
        assertThat(skipped.wizardCompleted()).isFalse();
        assertThat(skipped.wizardSkipped()).isTrue();

        var completed = service.updateWizard(true, true);
        assertThat(completed.wizardCompleted()).isTrue();
        assertThat(completed.wizardSkipped()).isFalse();

        // Corromper JSON -> fail-closed a estado vacío sin lanzar excepción
        Path cfg = tempDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME);
        Files.writeString(cfg, "{invalid-json");
        var afterCorrupt = new DesktopBrowserService(bridge, tempDir, spec -> Optional.empty(), Optional::empty, FIXED);
        assertThat(afterCorrupt.listBrowsers().selectedBrowserId()).isNull();
        assertThat(afterCorrupt.listBrowsers().wizardCompleted()).isFalse();

        // Symlink -> ignorado en lectura y rechazado en escritura
        Path outside = tempDir.resolve("outside.json");
        Files.writeString(outside, "{\"browserId\":\"brave\"}");
        Files.delete(cfg);
        Files.createSymbolicLink(cfg, outside);
        var afterSymlink = new DesktopBrowserService(bridge, tempDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);
        assertThat(afterSymlink.listBrowsers().selectedBrowserId()).isNull();
        assertThatThrownBy(() -> afterSymlink.updateWizard(true, false))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(500);
        Files.delete(cfg);

        // Permisos inseguros 0666 -> ignorado en lectura
        Files.writeString(cfg, "{\"browserId\":\"brave\",\"executable\":\"/usr/bin/brave-browser\"}");
        Files.setPosixFilePermissions(cfg, PosixFilePermissions.fromString("rw-rw-rw-"));
        var afterWorldWritable = new DesktopBrowserService(bridge, tempDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);
        assertThat(afterWorldWritable.listBrowsers().selectedBrowserId()).isNull();

        // Claves JSON duplicadas -> ignorado en lectura
        Files.writeString(cfg, "{\"browserId\":\"brave\",\"browserId\":\"chrome\"}");
        Files.setPosixFilePermissions(cfg, PosixFilePermissions.fromString("rw-------"));
        var afterDupKeys = new DesktopBrowserService(bridge, tempDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);
        assertThat(afterDupKeys.listBrowsers().selectedBrowserId()).isNull();

        // Traversal '..' en executable -> descartado en lectura sin perder el browserId válido
        Files.writeString(cfg, "{\"browserId\":\"brave\",\"executable\":\"/usr/bin/../../../tmp/brave-browser\"}");
        Files.setPosixFilePermissions(cfg, PosixFilePermissions.fromString("rw-------"));
        var afterTraversal = new DesktopBrowserService(bridge, tempDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);
        afterTraversal.updateWizard(true, false);
        assertThat(Files.readString(cfg)).doesNotContain("..");

        // Directorio de configuración symlink -> ignorado en lectura y rechazado en escritura
        Path realDir = tempDir.resolve("real-cfg");
        Files.createDirectories(realDir);
        Files.writeString(realDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME), "{\"browserId\":\"brave\"}");
        Files.setPosixFilePermissions(realDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME), PosixFilePermissions.fromString("rw-------"));
        Path linkDir = tempDir.resolve("link-cfg");
        Files.createSymbolicLink(linkDir, realDir);
        var symlinkDirService = new DesktopBrowserService(bridge, linkDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);
        assertThat(symlinkDirService.listBrowsers().selectedBrowserId()).isNull();
        assertThatThrownBy(() -> symlinkDirService.updateWizard(true, false))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(500);
    }

    @Test
    void revokeFailureLeavesMemoryAndDiskUnchanged() throws Exception {
        JudgeBridgeSecurity bridge = Mockito.mock(JudgeBridgeSecurity.class);
        UUID ws = UUID.randomUUID();
        DesktopBrowserService.ExecutableProbe probe = spec -> switch (spec.id()) {
            case "brave" -> Optional.of("/usr/bin/brave-browser");
            case "chrome" -> Optional.of("/usr/bin/google-chrome");
            default -> Optional.empty();
        };
        DesktopBrowserService service = new DesktopBrowserService(bridge, tempDir, probe, Optional::empty, FIXED);
        service.selectBrowser(ws, "brave");

        Mockito.doThrow(Api.conflict("reset concurrente")).when(bridge).revoke(ws);
        assertThatThrownBy(() -> service.selectBrowser(ws, "chrome"))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(409);

        assertThat(service.listBrowsers().selectedBrowserId()).isEqualTo("brave");
        String disk = Files.readString(tempDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME));
        assertThat(disk).contains("\"brave\"").doesNotContain("\"chrome\"");
    }

    @Test
    void rejectsStaleWorkspaceGenerationBeforeMutatingState() {
        Db db = Mockito.mock(Db.class);
        JudgeBridgeSecurity bridge = Mockito.mock(JudgeBridgeSecurity.class);
        UUID stale = UUID.randomUUID();
        Mockito.when(db.write(Mockito.eq(stale), Mockito.any()))
                .thenThrow(Api.conflict("Tu espacio de trabajo cambió. Recarga la página."));

        DesktopBrowserService service = new DesktopBrowserService(
                db, bridge, tempDir, spec -> Optional.of("/usr/bin/brave-browser"), Optional::empty, FIXED);

        assertThatThrownBy(() -> service.selectBrowser(stale, "brave"))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(409);
        assertThatThrownBy(() -> service.updateWizard(stale, true, false))
                .isInstanceOf(Api.class)
                .extracting(e -> ((Api) e).status).isEqualTo(409);
        assertThat(tempDir.resolve(DesktopBrowserService.CONFIG_FILE_NAME)).doesNotExist();
        Mockito.verifyNoInteractions(bridge);
    }

    @Test
    void mapsCommonDesktopEntriesSafely() {
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("brave-browser.desktop")).contains("brave");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("com.google.Chrome.desktop")).contains("chrome");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("google-chrome.desktop")).contains("chrome");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("chromium_chromium.desktop")).contains("chromium");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("microsoft-edge.desktop")).contains("edge");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("vivaldi-stable.desktop")).contains("vivaldi");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("opera.desktop")).contains("opera");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("firefox.desktop")).contains("firefox");
        assertThat(DesktopBrowserService.mapDesktopEntryToBrowserId("unknown.desktop")).isEmpty();
    }
}
