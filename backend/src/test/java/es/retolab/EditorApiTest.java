package es.retolab;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EditorApiTest {
    @Test void refusesContentionBeforeOpeningAnotherConnectionAndRecoversAfterIoFailure() throws Exception {
        var runner = mock(SandboxRunner.class);
        var api = new EditorApi(runner, new ObjectMapper());
        var query = new EditorApi.Query(Language.JAVA, "hover", "class A {}", 6, null);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(runner.analyzeEditor(anyString())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            throw new IOException();
        }).thenReturn(new byte[]{'[', ']'});
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> assertThrows(Api.class, () -> api.analyze(query)));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(429, assertThrows(Api.class, () -> api.analyze(query)).status);
                verify(runner, times(1)).analyzeEditor(anyString());
            } finally {
                release.countDown();
            }
            assertEquals(503, first.get().status);
            assertTrue(api.analyze(query).isArray());
        }
    }
}
