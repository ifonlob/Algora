package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** T04 (S-P2-1): validación estricta de Host, Origin, puertos efectivos y Sec-Fetch-Site. */
class LocalApiFilterTest {
    private final ObjectMapper json = new ObjectMapper();

    private MockHttpServletResponse run(LocalApiFilter filter, String method, String uri,
                                        int localPort, String host, String origin, String fetchSite,
                                        String appHeader, String forwardedHost) throws Exception {
        var req = new MockHttpServletRequest(method, uri);
        req.setLocalPort(localPort);
        if (host != null) req.addHeader("Host", host);
        if (origin != null) req.addHeader("Origin", origin);
        if (fetchSite != null) req.addHeader("Sec-Fetch-Site", fetchSite);
        if (appHeader != null) req.addHeader("X-RetoLab", appHeader);
        if (forwardedHost != null) req.addHeader("X-Forwarded-Host", forwardedHost);
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void acceptsConfiguredApiAndWebOriginsAndRejectsOtherPortsAndSameSite() throws Exception {
        var devFilter = new LocalApiFilter(json, 8741, "5173");

        // Permitidos (API dev 8741, proxy Vite web 5173, sin Origin CLI/descarga).
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "127.0.0.1:8741", null, null, null, null).getStatus())
                .isEqualTo(HttpServletResponse.SC_OK);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "localhost:8741", "http://localhost:5173", "same-origin", null, null).getStatus())
                .isEqualTo(HttpServletResponse.SC_OK);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "127.0.0.1:8741", "http://127.0.0.1:5173", "none", null, null).getStatus())
                .isEqualTo(HttpServletResponse.SC_OK);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "127.0.0.1:8741", "http://127.0.0.1:8741", "same-origin", null, null).getStatus())
                .isEqualTo(HttpServletResponse.SC_OK);

        // Rechazados (otros puertos, same-site, cross-site, Host externo/otro puerto, null, extensión, HTTPS).
        String[] badOrigins = {
                "http://127.0.0.1:3000",
                "http://localhost:8080",
                "http://127.0.0.1:18741",
                "http://127.0.0.1:05173",
                "http://127.0.0.1:0",
                "http://127.0.0.1:65536",
                "http://127.0.0.1:5173/",
                "http://127.0.0.1:5173@evil.com",
                "HTTP://127.0.0.1:5173",
                "http://LOCALHOST:5173",
                "http://[::1]:5173",
                "null",
                "https://127.0.0.1:5173",
                "chrome-extension://abcdefghijklmnopabcdefghijklmnop",
                "http://evil.com:5173",
        };
        for (String origin : badOrigins) {
            var res = run(devFilter, "GET", "/api/v1/backup", 8741, "127.0.0.1:8741", origin, null, null, null);
            assertThat(res.getStatus()).as("origin %s should be 403", origin).isEqualTo(403);
            assertThat(res.getHeader("Access-Control-Allow-Origin")).isNull();
        }
        assertThat(run(devFilter, "GET", "/api/v1/backup", 8741, "[::1]:8741", null, null, null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/backup", 8741, "127.0.0.1:08741", null, null, null, null).getStatus())
                .isEqualTo(403);
        var dupOrigin = new MockHttpServletRequest("GET", "/api/v1/workspace");
        dupOrigin.setLocalPort(8741);
        dupOrigin.addHeader("Host", "127.0.0.1:8741");
        dupOrigin.addHeader("Origin", "http://127.0.0.1:5173");
        dupOrigin.addHeader("Origin", "http://evil.com");
        var dupRes = new MockHttpServletResponse();
        devFilter.doFilter(dupOrigin, dupRes, new MockFilterChain());
        assertThat(dupRes.getStatus()).isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/backup", 8741, "127.0.0.1:8741", "http://127.0.0.1:5173", "same-site", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/backup", 8741, "127.0.0.1:8741", "http://127.0.0.1:5173", "cross-site", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "127.0.0.1:9999", null, null, null, "127.0.0.1:8741").getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, "evil.com", null, null, null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "GET", "/api/v1/workspace", 8741, null, null, null, null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(devFilter, "OPTIONS", "/api/v1/problems/116/official", 8741, "127.0.0.1:8741", "http://127.0.0.1:5173", null, null, null).getStatus())
                .isEqualTo(403);
    }

    @Test
    void enforcesPortableAndCustomPortsStrictly() throws Exception {
        var portable = new LocalApiFilter(json, 18741, "18741");
        assertThat(run(portable, "GET", "/api/v1/workspace", 18741, "127.0.0.1:18741", "http://127.0.0.1:18741", "same-origin", null, null).getStatus())
                .isEqualTo(200);
        assertThat(run(portable, "GET", "/api/v1/workspace", 18741, "127.0.0.1:18741", "http://127.0.0.1:5173", "same-origin", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run(portable, "GET", "/api/v1/workspace", 18741, "127.0.0.1:8741", null, null, null, null).getStatus())
                .isEqualTo(403);

        var custom = new LocalApiFilter(json, 8744, "5174");
        var customRes = run(custom, "GET", "/api/v1/workspace", 8744, "127.0.0.1:8744", "http://127.0.0.1:5174", "same-origin", null, null);
        assertThat(customRes.getStatus()).isEqualTo(200);
        assertThat(customRes.getHeader("Content-Security-Policy"))
                .contains("default-src 'self'")
                .contains("script-src 'self'")
                .contains("frame-ancestors 'none'")
                .contains("object-src 'none'")
                .doesNotContain("127.0.0.1:*");
        assertThat(run(custom, "GET", "/api/v1/workspace", 8744, "127.0.0.1:8744", "http://127.0.0.1:5173", "same-origin", null, null).getStatus())
                .isEqualTo(403);
    }
}
