package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.artifact.DaemonUploadAuthenticator;
import com.aliyun.autowonder.environment.AgentEnvironmentVariableResolver;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;

@RestController
@RequestMapping("/api/daemon")
public class DaemonRecoveryClaimController {

    private static final Set<String> RECOVERABLE_STATUSES = Set.of(
            DispatchStatus.DISPATCHED,
            DispatchStatus.ACKED,
            DispatchStatus.RUNNING
    );

    private final DaemonUploadAuthenticator authenticator;
    private final DispatchDao dispatchDao;
    private final AgentEnvironmentVariableResolver environmentVariableResolver;

    public DaemonRecoveryClaimController(DaemonUploadAuthenticator authenticator,
            DispatchDao dispatchDao,
            AgentEnvironmentVariableResolver environmentVariableResolver) {
        this.authenticator = authenticator;
        this.dispatchDao = dispatchDao;
        this.environmentVariableResolver = environmentVariableResolver;
    }

    private ExecutionOwnershipService ownership;
    private ExecutionFenceVerifier verifier;
    @org.springframework.beans.factory.annotation.Autowired
    public void setManagedExecution(ExecutionOwnershipService ownership,ExecutionFenceVerifier verifier) { this.ownership=ownership; this.verifier=verifier; }
    public ResponseEntity<?> claim(long dispatchId,String token) { return claim(dispatchId,token,null); }

    @PostMapping("/dispatches/{dispatchId}/recovery-claim")
    public ResponseEntity<?> claim(@PathVariable long dispatchId,
            @RequestParam("token") String token,
            @org.springframework.web.bind.annotation.RequestBody(required=false) ExecutionHttpController.GrantRequest proof) {
        var auth=authenticator.authenticate(dispatchId,token);
        if (!auth.isSuccess() || authenticator.isMutationFenced(dispatchId)) {
            return ResponseEntity.status(401).build();
        }
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null) {
            return ResponseEntity.notFound().build();
        }
        if(ownership!=null && dispatch.getTenantId()!=null && dispatch.getExecutorId()!=null
                && ownership.isManagedBinding(dispatch.getTenantId(),dispatch.getExecutorId())) {
            if(proof==null || proof.grant()==null || auth.getManagedPrincipal()==null) return ResponseEntity.status(401).build();
            var fence=proof.grant().fence();
            if(fence==null || fence.dispatchId()==null || fence.dispatchId().value()!=dispatchId) return ResponseEntity.status(401).build();
            try {
                if(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
                    var header=ManagedWriteGuard.parseGrant(attributes.getRequest());
                    if(header!=null && !header.equals(proof.grant()))throw new SecurityException("conflicting recovery proof");
                }
                // Same owner resumes; renewal validates the entire original fence, including expired
                // proof after a long pause. It does not create a replacement execution or change attempt.
                var renewed=ownership.renew(auth.getManagedPrincipal(),proof.grant());
                var response=new java.util.concurrent.atomic.AtomicReference<ResponseEntity<?>>();
                verifier.execute(auth.getManagedPrincipal(),renewed.grant(),()-> {
                    var current=dispatchDao.findById(dispatchId);
                    if(current==null || !RECOVERABLE_STATUSES.contains(current.getStatus()) || authenticator.isMutationFenced(dispatchId)) throw new SecurityException("recovery fenced");
                    Map<String,Object> body=new LinkedHashMap<>(); body.put("allowed",true); body.put("status",current.getStatus());
                    body.put("environmentVariables",current.getAgentVersionId()==null?Map.of():environmentVariableResolver.resolve(current.getTenantId(),current.getAgentVersionId()));
                    if(renewed.resultOriginCapsule()!=null) body.put("resultOriginCapsule",renewed.resultOriginCapsule());
                    body.put("executionGrant",com.aliyun.autowonder.json.JSON.parseObject(com.aliyun.autowonder.runtimeinstance.ManagedProtocol.encode(com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("executionGrant/v1",renewed.grant()))).getJSONObject("payload"));
                    response.set(ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body));
                });
                return response.get();
            } catch(SecurityException | IllegalStateException rejected) { return ResponseEntity.status(409).body(Map.of("allowed",false)); }
        }
        if (!RECOVERABLE_STATUSES.contains(dispatch.getStatus())
                || dispatch.getTenantId() == null || dispatch.getExecutorId() == null
                || dispatchDao.claimOwnedActive(dispatchId, dispatch.getTenantId(),
                        dispatch.getExecutorId()) != 1) {
            return ResponseEntity.status(409).body(Map.of(
                    "allowed", false,
                    "error", "dispatch is no longer recoverable"));
        }
        Map<String, String> environmentVariables = dispatch.getAgentVersionId() == null
                ? Map.of()
                : environmentVariableResolver.resolve(dispatch.getTenantId(), dispatch.getAgentVersionId());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("allowed", true);
        body.put("status", dispatch.getStatus());
        body.put("environmentVariables", environmentVariables);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}
