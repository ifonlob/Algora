package es.retolab;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class DebugApiTest {
    private final ObjectMapper json = new ObjectMapper();
    private final SandboxRunner runner = mock(SandboxRunner.class);

    @Test void refusesUnscopedOrNativeCommandsBeforeForwarding() throws Exception {
        var api = new DebugApi(runner, json);
        for (String request : new String[]{
                "{\"action\":\"poll\"}", "{\"action\":\"attach\",\"pid\":1}",
                "{\"action\":\"watch\",\"token\":\"" + "0".repeat(64) + "\",\"seq\":1,\"frame\":0,\"expressions\":[{}]}",
                "{\"action\":\"watch\",\"token\":\"" + "0".repeat(64) + "\",\"seq\":1,\"frame\":0,\"expressions\":[\"" + "a".repeat(121) + "\"]}",
                "{\"action\":\"start\",\"language\":\"C\",\"code\":\"x\",\"stdin\":\"\",\"breakpoints\":{},\"flags\":\"-O3\"}",
                "{\"action\":\"over\",\"token\":\"" + "0".repeat(64) + "\"}"}) {
            Api failure = assertThrows(Api.class, () -> api.debug(json.readTree(request)));
            assertEquals(400, failure.status);
        }
        verifyNoInteractions(runner);
    }
}
