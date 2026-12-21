package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;

import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(
        assignableTypes = {RuntimeControlController.class, RuntimeInstanceController.class, RuntimeBootstrapController.class, com.aliyun.autowonder.dispatch.ExecutionHttpController.class, com.aliyun.autowonder.dispatch.NativeTransportHttpController.class})
@Order(-1)
public class RuntimeControlExceptionHandler {
    @ExceptionHandler(RuntimeInstanceService.EnrollmentSelectionChanged.class)
    public ResponseEntity<?> enrollmentSelectionChanged(RuntimeInstanceService.EnrollmentSelectionChanged e) {
        return ResponseEntity.status(409).body(Result.failKeyed(
                ErrorCode.PARAM_INVALID.getCode(), "runtime.bootstrap.selection_changed", null,
                e.getMessage(), java.util.Map.of("recoveryAction", "REGENERATE_INSTALLATION_COMMAND")));
    }
    @ExceptionHandler(RuntimeInstanceService.InitializationRequired.class)
    public ResponseEntity<?> initializationRequired(RuntimeInstanceService.InitializationRequired e) {
        return ResponseEntity.status(409).body(Result.failKeyed(
                ErrorCode.PARAM_INVALID.getCode(), "runtime.bootstrap.initialization_required", null,
                e.getMessage(), java.util.Map.of("recoveryAction", "INITIALIZE_CONNECTION")));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<?> denied(SecurityException e) {
        return error(403, "runtime.control.denied", e);
    }

    @ExceptionHandler(ManagedCompatibilityGate.Unavailable.class)
    public ResponseEntity<?> unavailable(ManagedCompatibilityGate.Unavailable e) {
        return error(503, "runtime.control.unavailable", e);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException e) {
        return error(400, "runtime.control.invalid", e);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> conflict(IllegalStateException e) {
        return error(409, "runtime.control.conflict", e);
    }

    private ResponseEntity<?> error(int status, String key, RuntimeException e) {
        return ResponseEntity.status(status)
                .body(
                        Result.failKeyed(
                                ErrorCode.PARAM_INVALID.getCode(),
                                key,
                                null,
                                e.getMessage(),
                                null));
    }
}
