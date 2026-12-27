package com.aliyun.autowonder.auth.directory;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/directory/events/{sourceId}")
public class DirectoryEventController {
    private final DirectoryEventService events;

    public DirectoryEventController(DirectoryEventService events) {
        this.events = events;
    }

    @GetMapping
    public String challenge(@PathVariable Long sourceId, @RequestParam Map<String, String> query) {
        return events.challenge(sourceId, query);
    }

    @PostMapping
    public Object receive(
            @PathVariable Long sourceId,
            @RequestBody String body,
            @RequestParam Map<String, String> query,
            @RequestHeader Map<String, String> headers) {
        return events.receive(sourceId, body, query, headers);
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Map<String, String>> failure() {
        return ResponseEntity.status(403).body(Map.of("error", "EVENT_VERIFICATION_FAILED"));
    }
}
