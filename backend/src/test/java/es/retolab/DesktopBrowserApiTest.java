package es.retolab;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DesktopBrowserApiTest {

    @TempDir
    Path tempDir;

    private MockMvc mvc;
    private JudgeBridgeSecurity bridge;

    @BeforeEach
    void setup() {
        bridge = Mockito.mock(JudgeBridgeSecurity.class);
        DesktopBrowserService service = new DesktopBrowserService(
                bridge,
                tempDir,
                spec -> "brave".equals(spec.id()) ? Optional.of("/usr/bin/brave-browser") : Optional.empty(),
                () -> Optional.of("brave"),
                Clock.fixed(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC));
        var json = new ObjectMapper().findAndRegisterModules();
        mvc = MockMvcBuilders.standaloneSetup(new DesktopBrowserApi(service))
                .setControllerAdvice(new ApiErrors())
                .addFilters(new LocalApiFilter(json, 18741, 18741))
                .build();
    }

    @Test
    void endpointsRequireLocalOriginAndSupportBrowserAndWizardLifecycle() throws Exception {
        UUID ws = UUID.randomUUID();
        String origin = "http://127.0.0.1:18741";
        org.springframework.test.web.servlet.request.RequestPostProcessor onPort = req -> {
            req.setLocalPort(18741);
            req.setServerPort(18741);
            return req;
        };

        // Origen ajeno -> bloqueado por LocalApiFilter
        mvc.perform(get("/api/v1/desktop/browsers")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", "http://evil.example"))
                .andExpect(status().isForbidden());

        // PUT sin cabecera X-RetoLab -> bloqueado por LocalApiFilter
        mvc.perform(put("/api/v1/desktop/browser")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", origin)
                        .header(Api.WORKSPACE, ws.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"browserId\":\"brave\"}"))
                .andExpect(status().isForbidden());

        // Listado válido
        mvc.perform(get("/api/v1/desktop/browsers")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", origin)
                        .header("X-RetoLab", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.browsers.length()").value(7))
                .andExpect(jsonPath("$.defaultBrowserId").value("brave"))
                .andExpect(jsonPath("$.browsers[0].id").value("brave"))
                .andExpect(jsonPath("$.browsers[0].available").value(true))
                .andExpect(jsonPath("$.browsers[0].tier").value("CERTIFIED"));

        // Selección válida con sesión previa activa revoca la sesión anterior
        Mockito.when(bridge.status()).thenReturn(new JudgeBridgeSecurity.BridgeStatus(
                true, true, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", null, null, null, java.util.Set.of(), null, false, false, false, false));
        mvc.perform(put("/api/v1/desktop/browser")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", origin)
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, ws.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"browserId\":\"brave\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedPreviousSession").value(true))
                .andExpect(jsonPath("$.catalog.selectedBrowserId").value("brave"));
        Mockito.verify(bridge).revoke(ws);

        // Estado del asistente
        mvc.perform(put("/api/v1/desktop/wizard")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", origin)
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, ws.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true,\"skipped\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.wizardCompleted").value(true))
                .andExpect(jsonPath("$.wizardSkipped").value(false));

        // Navegador no válido -> 400
        mvc.perform(put("/api/v1/desktop/browser")
                        .with(onPort)
                        .header("Host", "127.0.0.1:18741")
                        .header("Origin", origin)
                        .header("X-RetoLab", "1")
                        .header(Api.WORKSPACE, ws.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"browserId\":\"evil\"}"))
                .andExpect(status().isBadRequest());
    }
}
