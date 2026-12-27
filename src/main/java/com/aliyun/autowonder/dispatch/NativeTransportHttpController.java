package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.NativeTransportProtocol.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import javax.servlet.http.HttpServletRequest;

/** Architecture-private Worker-only pair. A permit is not an ExecutionGrant or MCP token. */
@RestController
public final class NativeTransportHttpController {
    private final NativeTransportService service;
    public NativeTransportHttpController(NativeTransportService service){this.service=service;}
    @PostMapping(ExecutionWorkerAuthFilter.ROOT+"/native-transport/admit")
    public ResponseEntity<NativeTransportPermit> admit(HttpServletRequest request,@RequestBody AdmitRequest body) {
        return response(service.admit(worker(request),body));
    }
    @PostMapping(ExecutionWorkerAuthFilter.ROOT+"/native-transport/renew")
    public ResponseEntity<NativeTransportPermit> renew(HttpServletRequest request,@RequestBody RenewRequest body) {
        return response(service.renew(worker(request),body));
    }
    private static ExecutionWorkerAuthFilter.WorkerPrincipal worker(HttpServletRequest request) {
        if(request.getAttribute(ExecutionWorkerAuthFilter.PRINCIPAL) instanceof ExecutionWorkerAuthFilter.WorkerPrincipal p) return p;
        throw NativeTransportProtocol.invalid();
    }
    private static ResponseEntity<NativeTransportPermit> response(NativeTransportPermit value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
