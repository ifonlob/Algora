package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.resource.NoResourceFoundException;

final class Api extends RuntimeException {
    static final String WORKSPACE = "X-RetoLab-Workspace";
    static final String PREFERENCES_VERSION = "X-RetoLab-Preferences-Version";
    final int status;
    final String code;

    Api(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static Api invalid(String message) { return new Api(400, "entrada_invalida", message); }
    static Api missing(String message) { return new Api(404, "no_encontrado", message); }
    static Api conflict(String message) { return new Api(409, "conflicto", message); }
    static Api busy(String message) { return new Api(429, "ocupado", message); }

    ProblemDetail detail(UUID id) {
        var detail = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(status), getMessage());
        detail.setType(URI.create("urn:retolab:error:" + code));
        detail.setTitle("Algora");
        detail.setProperty("code", code);
        detail.setProperty("diagnosticId", id);
        return detail;
    }
}

@RestControllerAdvice
class ApiErrors {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(Api.class)
    ResponseEntity<ProblemDetail> domain(Api error) {
        return ResponseEntity.status(error.status).body(error.detail(UUID.randomUUID()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class, jakarta.validation.ConstraintViolationException.class})
    ResponseEntity<ProblemDetail> badRequest(Exception error) {
        String field = error instanceof MethodArgumentNotValidException e && e.getFieldError() != null
                ? " Revisa el campo «" + e.getFieldError().getField() + "»." : "";
        return domain(Api.invalid("Los datos no tienen el formato permitido." + field));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemDetail> invalidRelation() {
        return domain(Api.conflict("Los datos no son compatibles con el estado actual. Recarga y vuelve a intentarlo."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemDetail> missing() {
        return domain(Api.missing("No existe este recurso."));
    }

    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> missingHeader() {
        return domain(Api.invalid("Falta identificar el espacio de trabajo. Recarga la página."));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception error) {
        UUID id = UUID.randomUUID();
        LOG.warn("Incidencia {} ({})", id, error.getClass().getSimpleName());
        return ResponseEntity.status(500).body(new Api(500, "servicio",
                "No se pudo completar la operación. Vuelve a intentarlo.").detail(id));
    }
}

@Component
@org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 20)
class LocalApiFilter extends OncePerRequestFilter {
    private static final Pattern SESSION_TRANSITION =
            Pattern.compile("/api/v1/sessions/[0-9a-fA-F-]{36}/(?:pause|resume)");
    private static final Pattern LOCAL_AUTHORITY =
            Pattern.compile("^(localhost|127\\.0\\.0\\.1)(?::([1-9][0-9]{0,4}))?$");
    private final ObjectMapper json;
    private final int configuredApiPort;
    private final Integer configuredWebPort;

    LocalApiFilter(ObjectMapper json) {
        this(json, 80, (Integer) null);
    }

    @Autowired
    LocalApiFilter(ObjectMapper json,
                   @Value("${server.port:8741}") int configuredApiPort,
                   @Value("${retolab.web-port:5173}") String webPort) {
        this(json, configuredApiPort, parsePort(webPort));
    }

    LocalApiFilter(ObjectMapper json, int configuredApiPort, Integer configuredWebPort) {
        this.json = json;
        this.configuredApiPort = configuredApiPort;
        this.configuredWebPort = configuredWebPort;
    }

    private static Integer parsePort(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            int port = Integer.parseInt(raw.strip());
            return (port >= 1 && port <= 65535) ? port : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean matchesPort(String authority, int... allowedPorts) {
        if (authority == null) return false;
        var matcher = LOCAL_AUTHORITY.matcher(authority);
        if (!matcher.matches()) return false;
        String portText = matcher.group(2);
        int port;
        if (portText == null) {
            port = 80;
        } else {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        for (int allowed : allowedPorts) {
            if (allowed > 0 && port == allowed) return true;
        }
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(JudgeBridgeFilter.VERIFIED_BRIDGE_ATTR));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy",
                "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                        + "font-src 'self' data:; img-src 'self' data: blob:; connect-src 'self'; "
                        + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'; object-src 'none'");
        int effectiveApiPort = request.getLocalPort() > 0 ? request.getLocalPort()
                : (configuredApiPort > 0 ? configuredApiPort : request.getServerPort());
        boolean uniqueHeaders = java.util.Collections.list(request.getHeaders("Host")).size() == 1
                && java.util.Collections.list(request.getHeaders("Origin")).size() <= 1
                && java.util.Collections.list(request.getHeaders("Sec-Fetch-Site")).size() <= 1;
        String host = request.getHeader("Host");
        String origin = request.getHeader("Origin");
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        boolean hostOk = uniqueHeaders && matchesPort(host, effectiveApiPort);
        boolean originOk = origin == null || (origin.startsWith("http://")
                && matchesPort(origin.substring(7),
                        configuredWebPort != null ? new int[]{effectiveApiPort, configuredWebPort}
                                : new int[]{effectiveApiPort}));
        boolean fetchSiteOk = fetchSite == null || "same-origin".equals(fetchSite) || "none".equals(fetchSite);
        boolean bridgeHeaderPresent = request.getHeaders("X-RetoLab-Bridge").hasMoreElements();
        if (bridgeHeaderPresent || !hostOk || !originOk || !fetchSiteOk) {
            reject(response, new Api(403, "solo_local", "Abre Algora desde su dirección local."));
            return;
        }
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
            if (!"1".equals(request.getHeader("X-RetoLab"))) {
                reject(response, new Api(403, "origen", "La acción debe iniciarse desde Algora."));
                return;
            }
            if ("POST".equals(request.getMethod()) || "PUT".equals(request.getMethod())) {
                long length = request.getContentLengthLong();
                long max = request.getRequestURI().equals("/api/v1/backup") ? 32L * 1024 * 1024 : 512L * 1024;
                if (length < 0 || length > max) {
                    reject(response, new Api(413, "tamano", "La solicitud supera el tamaño permitido."));
                    return;
                }
                boolean transition = "PUT".equals(request.getMethod())
                        && SESSION_TRANSITION.matcher(request.getRequestURI()).matches();
                if (transition && length != 0) {
                    reject(response, Api.invalid("La pausa y la reanudación no admiten cuerpo."));
                    return;
                }
                String type = request.getContentType();
                if (!transition && (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))) {
                    reject(response, new Api(415, "formato", "Envía los datos como JSON."));
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, Api error) throws IOException {
        response.setStatus(error.status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), error.detail(UUID.randomUUID()));
    }
}
