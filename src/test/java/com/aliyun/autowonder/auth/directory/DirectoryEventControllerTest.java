package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.Map;

class DirectoryEventControllerTest {
    private final DirectoryEventService events = mock(DirectoryEventService.class);
    private final DirectoryEventController controller = new DirectoryEventController(events);

    @Test
    void challengeDelegatesQuery() {
        Map<String, String> query = Map.of("echostr", "abc");
        when(events.challenge(3L, query)).thenReturn("abc");

        assertEquals("abc", controller.challenge(3L, query));

        verify(events).challenge(3L, query);
    }

    @Test
    void receiveDelegatesBodyQueryAndHeaders() {
        String body = "{\"encrypt\":\"x\"}";
        Map<String, String> query = Map.of("timestamp", "1");
        Map<String, String> headers = Map.of("X-Lark-Signature", "sig");
        when(events.receive(3L, body, query, headers)).thenReturn(Map.of("code", 0));

        Object response = controller.receive(3L, body, query, headers);

        assertEquals(Map.of("code", 0), response);
        verify(events).receive(3L, body, query, headers);
    }

    @Test
    void failureHandlerReturnsForbiddenVerificationError() {
        ResponseEntity<Map<String, String>> response = controller.failure();

        assertEquals(403, response.getStatusCode().value());
        assertEquals(Map.of("error", "EVENT_VERIFICATION_FAILED"), response.getBody());
    }
}
