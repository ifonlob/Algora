package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class JudgeBridgeFilter extends OncePerRequestFilter {
    static final String VERIFIED_BRIDGE_ATTR = JudgeBridgeFilter.class.getName() + ".VERIFIED";
    static final String BRIDGE_SESSION_ATTR = JudgeBridgeFilter.class.getName() + ".SESSION";

    private static final String BRIDGE_PREFIX = "/api/v1/judge-bridge";
    private static final String PAIR_COMPLETE_PATH = "/api/v1/judge-bridge/pair/complete";
    private static final String PAIR_AUTO_PATH = "/api/v1/judge-bridge/pair/auto";
    private static final String PAIR_CHALLENGE_PATH = "/api/v1/judge-bridge/pair/challenge";
    private static final Pattern ALLOWED_ROUTE = Pattern.compile(
            "^/api/v1/judge-bridge/(pair/complete|pair/auto|pair/challenge|session/check|pending|unlink|intents/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/(claim|observed|authorize-submit|pre-submit-check|progress))$");
    private static final Pattern EXTENSION_ORIGIN = Pattern.compile("^chrome-extension://([a-p]{32})$");
    private static final int MAX_BODY_BYTES = 4096;

    private final JudgeBridgeSecurity security;
    private final ObjectMapper json;

    JudgeBridgeFilter(JudgeBridgeSecurity security, ObjectMapper json) {
        this.security = security;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String rawUri = request.getRequestURI();
        return rawUri == null || !rawUri.startsWith(BRIDGE_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        setSecurityHeaders(response);
        String rawUri = request.getRequestURI();
        if (hasUnsafeUriChars(rawUri)) {
            reject(response, new Api(403, "ruta_invalida", "La ruta solicitada no está permitida."));
            return;
        }
        if (!security.isStaticallyConfigured()) {
            reject(response, new Api(403, "puente_desactivado",
                    "El puente local de extensión está desactivado hasta autorización (G1)."));
            return;
        }
        if (!ALLOWED_ROUTE.matcher(rawUri).matches()) {
            reject(response, Api.missing("No existe este recurso del puente."));
            return;
        }

        int effectiveApiPort = request.getLocalPort() > 0 ? request.getLocalPort()
                : (security.instancePort() > 0 ? security.instancePort() : request.getServerPort());

        String originExtensionId = validateCommonHeaders(request, effectiveApiPort);
        if (originExtensionId == null) {
            reject(response, new Api(403, "origen_invalido", "La solicitud no cumple las reglas del puente local."));
            return;
        }
        String originHeader = "chrome-extension://" + originExtensionId;

        String method = request.getMethod();
        if ("OPTIONS".equals(method)) {
            if (!security.allowOptionsRequest()) {
                reject(response, new Api(429, "demasiadas_solicitudes", "Demasiadas consultas previas. Espera un momento."));
                return;
            }
            if (request.getContentLengthLong() > 0) {
                reject(response, Api.invalid("La consulta previa OPTIONS no admite cuerpo."));
                return;
            }
            if (!security.allowsCorsOrigin(originExtensionId)) {
                reject(response, new Api(403, "extension_no_autorizada", "La extensión no coincide con la sesión activa."));
                return;
            }
            response.setHeader("Access-Control-Allow-Origin", originHeader);
            response.setHeader("Access-Control-Allow-Methods", "POST, OPTIONS");
            response.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, X-RetoLab-Bridge");
            response.setHeader("Access-Control-Max-Age", "0");
            response.setHeader("Vary", "Origin, Access-Control-Request-Method, Access-Control-Request-Headers");
            response.setHeader("Cache-Control", "no-store");
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }

        if (!"POST".equals(method)) {
            response.setHeader("Allow", "POST, OPTIONS");
            reject(response, new Api(405, "metodo_no_permitido", "Método HTTP no permitido en el puente local."));
            return;
        }

        String bridgeHeader = singleHeader(request, "X-RetoLab-Bridge");
        if (!"1".equals(bridgeHeader)) {
            reject(response, new Api(403, "cabecera_puente", "Falta la cabecera obligatoria del puente local."));
            return;
        }

        String contentType = singleHeader(request, "Content-Type");
        String normalizedType = contentType == null ? null : contentType.strip().toLowerCase(Locale.ROOT);
        if (normalizedType == null
                || (!normalizedType.equals("application/json") && !normalizedType.startsWith("application/json;"))) {
            reject(response, new Api(415, "formato", "Envía los datos como JSON."));
            return;
        }

        long declaredLength = request.getContentLengthLong();
        if (declaredLength <= 0 || declaredLength > MAX_BODY_BYTES) {
            reject(response, new Api(413, "tamano", "La solicitud supera el tamaño permitido."));
            return;
        }

        JudgeBridgeSecurity.BridgeSessionView session = null;
        if (PAIR_COMPLETE_PATH.equals(rawUri) || PAIR_AUTO_PATH.equals(rawUri) || PAIR_CHALLENGE_PATH.equals(rawUri)) {
            if (!security.isEnabled()) {
                reject(response, new Api(403, "puente_desactivado",
                        "El puente local de extensión está desactivado hasta autorización (G1)."));
                return;
            }
        } else {
            String authHeader = singleHeader(request, "Authorization");
            if (authHeader == null) {
                reject(response, security.recordAuthFailure());
                return;
            }
            try {
                session = security.authenticate(authHeader, originExtensionId, effectiveApiPort);
            } catch (Api api) {
                reject(response, api);
                return;
            }
        }

        byte[] body = readBounded(request.getInputStream());
        if (body == null || body.length == 0) {
            reject(response, new Api(413, "tamano", "La solicitud supera el tamaño permitido."));
            return;
        }

        // Revalidar G1 tras readBounded para evitar carrera entre lectura de cuerpo y ejecución.
        if (!security.isEnabled()) {
            reject(response, new Api(403, "puente_desactivado",
                    "El puente local de extensión está desactivado hasta autorización (G1)."));
            return;
        }

        response.setHeader("Access-Control-Allow-Origin", originHeader);
        response.setHeader("Vary", "Origin");
        request.setAttribute(VERIFIED_BRIDGE_ATTR, Boolean.TRUE);
        if (session != null) {
            request.setAttribute(BRIDGE_SESSION_ATTR, session);
        }
        chain.doFilter(new CachedBodyRequest(request, body), response);
    }

    private String validateCommonHeaders(HttpServletRequest request, int effectiveApiPort) {
        String host = singleHeader(request, "Host");
        if (!("127.0.0.1:" + effectiveApiPort).equals(host)) {
            return null;
        }
        String origin = singleHeader(request, "Origin");
        if (origin == null) return null;
        Matcher matcher = EXTENSION_ORIGIN.matcher(origin);
        if (!matcher.matches()) return null;
        String extensionId = matcher.group(1);
        if (!security.allowedExtensionIds().contains(extensionId)) {
            return null;
        }
        if (hasAnyHeader(request, "Cookie")
                || hasAnyHeader(request, "Transfer-Encoding")
                || hasAnyHeader(request, "Content-Encoding")) {
            return null;
        }
        if (!"none".equals(singleHeader(request, "Sec-Fetch-Site"))
                || !"cors".equals(singleHeader(request, "Sec-Fetch-Mode"))
                || !"empty".equals(singleHeader(request, "Sec-Fetch-Dest"))) {
            return null;
        }
        return extensionId;
    }

    private static boolean hasUnsafeUriChars(String uri) {
        if (uri.contains("..") || uri.contains("//") || uri.contains(";")
                || uri.contains("%") || uri.contains("\\")) {
            return true;
        }
        for (int i = 0; i < uri.length(); i++) {
            char c = uri.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }

    private static boolean hasAnyHeader(HttpServletRequest request, String name) {
        return request.getHeaders(name).hasMoreElements();
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        List<String> values = Collections.list(request.getHeaders(name));
        return values.size() == 1 ? values.getFirst() : null;
    }

    private static byte[] readBounded(InputStream input) throws IOException {
        var out = new ByteArrayOutputStream(Math.min(MAX_BODY_BYTES, 512));
        byte[] buffer = new byte[512];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > MAX_BODY_BYTES) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static void setSecurityHeaders(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "no-store");
    }

    private void reject(HttpServletResponse response, Api error) throws IOException {
        response.setStatus(error.status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), error.detail(UUID.randomUUID()));
    }

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override public int getContentLength() { return body.length; }
        @Override public long getContentLengthLong() { return body.length; }

        @Override
        public ServletInputStream getInputStream() {
            var stream = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public boolean isFinished() { return stream.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener readListener) {}
                @Override public int read() { return stream.read(); }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
