package com.aliyun.autowonder.aiusage;

import com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest;
import com.aliyun.autowonder.artifact.DaemonUploadAuthenticator;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

@lombok.extern.slf4j.Slf4j
@RestController
@RequestMapping("/api/daemon")
public class DaemonTaskUsageController {

    static final int MAX_USAGE_ENTRIES = 1000;

    private final DaemonUploadAuthenticator authenticator;
    private final DispatchAiUsageService usageService;

    public DaemonTaskUsageController(DaemonUploadAuthenticator authenticator, DispatchAiUsageService usageService) {
        this.authenticator = authenticator;
        this.usageService = usageService;
    }

    @PostMapping("/tasks/{taskId}/usage")
    public ResponseEntity<?> reportUsage(@PathVariable String taskId,
                                         @RequestParam(value = "dispatchId", required = false) String dispatchIdParam,
                                         @RequestParam(value = "token", required = false) String token,
                                         @RequestBody(required = false) TaskUsageReportRequest request,
                                         HttpServletRequest httpRequest) {
        Long dispatchId = parseDispatchId(dispatchIdParam != null && !dispatchIdParam.isBlank() ? dispatchIdParam : taskId);
        if (dispatchId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "invalid dispatch id"));
        }
        return recordUsageResponse(dispatchId, resolveToken(token, httpRequest), request);
    }

    /**
     * Collects the credits a forced-cancelled execution already recorded locally.
     *
     * <p>Cancellation fenced business artifacts and workitem mutations, but the
     * already-collected usage must still reach billing: this endpoint accepts
     * usage-only entries for a dispatch the executor token owns, writes
     * {@code dispatch_ai_usage} idempotently, and never touches status, artifacts,
     * comments or any other business output.
     */
    @PostMapping("/dispatches/{dispatchId}/usage")
    public ResponseEntity<?> reportDispatchUsage(@PathVariable long dispatchId,
                                                 @RequestParam(value = "token", required = false) String token,
                                                 @RequestBody(required = false) TaskUsageReportRequest request,
                                                 HttpServletRequest httpRequest) {
        return recordUsageResponse(dispatchId, resolveToken(token, httpRequest), request);
    }

    private ResponseEntity<?> recordUsageResponse(long dispatchId, String authToken, TaskUsageReportRequest request) {
        if (authToken == null) {
            return ResponseEntity.status(401).build();
        }
        try {
            DaemonUploadAuthenticator.AuthResult auth = authenticator.authenticate(dispatchId, authToken);
            if (!auth.isSuccess()) {
                return ResponseEntity.status(401).build();
            }
            ResponseEntity<?> oversized = rejectOversized(request);
            if (oversized != null) {
                return oversized;
            }
            int recorded = recordUsage(auth, dispatchId, request);
            return ResponseEntity.ok(Map.of("status", "accepted", "entries", recorded));
        } catch (SecurityException denied) {
            // Usage reporters interpret HTTP 2xx as delivered; a rejected Managed
            // receipt must not be converted by the general global-200 handler.
            return ResponseEntity.status(403).build();
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            throw conflict; // Keep the global HTTP 409 contract for integrity violations.
        } catch (RuntimeException failure) {
            log.error("usage report failed dispatchId={}", dispatchId, failure);
            return ResponseEntity.status(500).build();
        }
    }

    private int recordUsage(DaemonUploadAuthenticator.AuthResult auth, long dispatchId,
                            TaskUsageReportRequest request) {
        if (auth.getManagedPrincipal() != null) {
            if (request != null && request.getNativeUsageScopes() != null)
                return usageService.recordManagedNativeTaskUsage(auth.getManagedPrincipal(), dispatchId,
                        request.getResultOriginCapsule(), request.getNativeUsageScopes(), request.getUsage());
            return usageService.recordManagedTaskUsage(auth.getManagedPrincipal(), dispatchId,
                    request != null ? request.getResultOriginCapsule() : null,
                    request != null ? request.getUsage() : null);
        }
        return usageService.recordUsage(auth.getTenantId(), dispatchId,
                request != null ? request.getUsage() : null);
    }

    private ResponseEntity<?> rejectOversized(TaskUsageReportRequest request) {
        if (request == null || request.getUsage() == null || request.getUsage().size() <= MAX_USAGE_ENTRIES) {
            return null;
        }
        return ResponseEntity.badRequest()
                .body(Map.of("error", "too many usage entries", "maxEntries", MAX_USAGE_ENTRIES));
    }

    private String resolveToken(String token, HttpServletRequest httpRequest) {
        String resolved = token != null && !token.isBlank() ? token
                : bearerToken(httpRequest.getHeader("Authorization"));
        return resolved == null || resolved.isBlank() ? null : resolved;
    }

    private Long parseDispatchId(String dispatchId) {
        try {
            return Long.parseLong(dispatchId);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String bearerToken(String authorization) {
        if (authorization == null) {
            return null;
        }
        String prefix = "Bearer ";
        return authorization.startsWith(prefix) ? authorization.substring(prefix.length()) : authorization;
    }
}
