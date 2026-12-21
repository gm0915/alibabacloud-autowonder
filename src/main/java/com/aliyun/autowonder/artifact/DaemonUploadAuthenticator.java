package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DaemonUploadAuthenticator {

    private static final Logger log = LoggerFactory.getLogger(DaemonUploadAuthenticator.class);

    private com.aliyun.autowonder.dispatch.DispatchRecoveryService recovery;
    @org.springframework.beans.factory.annotation.Autowired
    public void setRecovery(com.aliyun.autowonder.dispatch.DispatchRecoveryService service) { recovery = service; }

    /** Checkpoints may still be uploaded to acknowledge stopping; business writes may not. */
    public boolean isMutationFenced(long dispatchId) {
        DispatchDO d = dispatchDao.findById(dispatchId);
        return d == null || "CANCELED".equals(d.getStatus()) || (recovery != null && recovery.fenced(d));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;

    private boolean validBinding(ExecutorDO executor, DispatchDO dispatch) {
        if (executor.getManagementMode() == null || "legacy".equals(executor.getManagementMode()))
            return dispatch.getExecutionEpoch() == null && dispatch.getOwnerWorkerGeneration() == null;
        return "managed".equals(executor.getManagementMode()) && executor.getRuntimeInstanceId() != null
                && executor.getRuntimeInstanceId() > 0 && executor.getWorkerGeneration() != null
                && executor.getWorkerGeneration() > 0 && java.util.Objects.equals(executor.getTenantId(), dispatch.getTenantId())
                && (executor.getIsDeleted() == null || executor.getIsDeleted() == 0);
    }

    private final DispatchDao dispatchDao;
    private final ExecutorDao executorDao;
    private final TokenService tokenService;
    private final DispatchRuntimeEventDao runtimeEventDao;

    public DaemonUploadAuthenticator(DispatchDao dispatchDao, ExecutorDao executorDao,
                                     TokenService tokenService, DispatchRuntimeEventDao runtimeEventDao) {
        this.dispatchDao = dispatchDao;
        this.executorDao = executorDao;
        this.tokenService = tokenService;
        this.runtimeEventDao = runtimeEventDao;
    }

    public AuthResult authenticate(long dispatchId, String token) {
        DispatchDO d = dispatchDao.findById(dispatchId);
        if (d == null) {
            log.info("upload auth failed dispatchId={} reason=dispatch_not_found", dispatchId);
            return AuthResult.fail();
        }
        ExecutorDO e = executorDao.findById(d.getExecutorId());
        if (e == null || !tokenService.validate(e.getTokenRef(), token) || !validBinding(e, d)) {
            log.info("upload auth failed dispatchId={} reason=executor_or_token_invalid", dispatchId);
            return AuthResult.fail();
        }
        log.info("upload auth ok dispatchId={} tenantId={} workitemId={}", dispatchId, d.getTenantId(), d.getWorkitemId());
        var failover = runtimeEventDao.findLatestByDispatchAndType(d.getTenantId(), dispatchId, "dispatch.executor_failover");
        String archiveIdentity = d.getExecutorId() + ":" + (failover == null ? "none" : failover.getEventId());
        var result=AuthResult.success(d.getTenantId(), d.getWorkitemId(), d.getAgentId(), d.getResumeMode(),
                d.executionSourceType(), archiveIdentity);
        if("managed".equals(e.getManagementMode()) && e.getRuntimeInstanceId()!=null && e.getWorkerGeneration()!=null
                && java.util.Objects.equals(e.getTenantId(),d.getTenantId()) && (e.getIsDeleted()==null || e.getIsDeleted()==0))
            result.managedPrincipal=new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(e.getTenantId(),e.getId(),e.getRuntimeInstanceId(),e.getWorkerGeneration(),e.getTokenRef());
        result.completedManagedDispatch = result.managedPrincipal != null && DispatchStatus.isNonCancelledTerminal(d.getStatus());
        if (managedWrites != null) managedWrites.captureDaemon(dispatchId, result.managedPrincipal);
        return result;
    }

    AutoCloseable completedArtifactScope(long dispatchId, AuthResult authenticated) {
        if (!authenticated.completedManagedDispatch() || managedWrites == null)
            throw new SecurityException("completed artifact requires an authenticated managed worker");
        return managedWrites.completedArtifactScope(dispatchId, authenticated.getManagedPrincipal(),
                authenticated.getSourceType(), authenticated.getWorkitemId());
    }

    void lockManagedArtifactOwner(AuthResult authenticated) {
        managedWrites.verifyForCommit(authenticated.getTenantId());
    }

    public enum DetailedAuthStatus { OK, DISPATCH_NOT_FOUND, TOKEN_INVALID }

    public record DetailedAuthResult(DetailedAuthStatus status, DispatchDO dispatch) {}

    /**
     * Same validation chain as {@link #authenticate} but separates "dispatch missing" from
     * "token invalid" so the debug-log issuing endpoint can answer 404 vs 403 per contract.
     */
    public DetailedAuthResult authenticateDetailed(long dispatchId, String token) {
        DispatchDO d = dispatchDao.findById(dispatchId);
        if (d == null) {
            log.info("detailed upload auth failed dispatchId={} reason=dispatch_not_found", dispatchId);
            return new DetailedAuthResult(DetailedAuthStatus.DISPATCH_NOT_FOUND, null);
        }
        ExecutorDO e = d.getExecutorId() == null ? null : executorDao.findById(d.getExecutorId());
        if (e == null || !tokenService.validate(e.getTokenRef(), token) || !validBinding(e, d)) {
            log.info("detailed upload auth failed dispatchId={} reason=executor_or_token_invalid",
                    dispatchId);
            return new DetailedAuthResult(DetailedAuthStatus.TOKEN_INVALID, d);
        }
        if(managedWrites!=null) managedWrites.captureDaemon(dispatchId,"managed".equals(e.getManagementMode())
                ?new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(e.getTenantId(),e.getId(),e.getRuntimeInstanceId(),e.getWorkerGeneration(),e.getTokenRef()):null);
        return new DetailedAuthResult(DetailedAuthStatus.OK, d);
    }

    public static class AuthResult {
        private com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal managedPrincipal;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal getManagedPrincipal() { return managedPrincipal; }
        private boolean completedManagedDispatch;
        boolean completedManagedDispatch() { return completedManagedDispatch; }
        private final boolean success;
        private final long tenantId;
        private final long workitemId;
        private final long agentId;
        private final String resumeMode;
        private final ExecutionSourceType sourceType;
        private final String runtimeArchiveIdentity;

        private AuthResult(boolean success, long tenantId, long workitemId, long agentId, String resumeMode,
                           ExecutionSourceType sourceType, String runtimeArchiveIdentity) {
            this.success = success;
            this.tenantId = tenantId;
            this.workitemId = workitemId;
            this.agentId = agentId;
            this.resumeMode = resumeMode;
            this.sourceType = sourceType;
            this.runtimeArchiveIdentity = runtimeArchiveIdentity;
        }

        public static AuthResult success(long tenantId, long workitemId, long agentId) {
            return success(tenantId, workitemId, agentId, null, ExecutionSourceType.WORKITEM);
        }

        public static AuthResult success(long tenantId, long workitemId, long agentId, String resumeMode) {
            return success(tenantId, workitemId, agentId, resumeMode, ExecutionSourceType.WORKITEM);
        }

        public static AuthResult success(long tenantId, long workitemId, long agentId, String resumeMode,
                                         ExecutionSourceType sourceType) {
            return success(tenantId, workitemId, agentId, resumeMode, sourceType, null);
        }

        public static AuthResult success(long tenantId, long workitemId, long agentId, String resumeMode,
                                         ExecutionSourceType sourceType, String runtimeArchiveIdentity) {
            return new AuthResult(true, tenantId, workitemId, agentId, resumeMode,
                    sourceType == null ? ExecutionSourceType.WORKITEM : sourceType, runtimeArchiveIdentity);
        }

        public static AuthResult fail() {
            return new AuthResult(false, 0, 0, 0, null, ExecutionSourceType.WORKITEM, null);
        }

        public boolean isSuccess() { return success; }
        public long getTenantId() { return tenantId; }
        public long getWorkitemId() { return workitemId; }
        public long getAgentId() { return agentId; }
        public String getResumeMode() { return resumeMode; }
        public ExecutionSourceType getSourceType() { return sourceType; }
        public String getRuntimeArchiveIdentity() { return runtimeArchiveIdentity; }
        public boolean isInteractionDispatch() {
            return "COMMENT_INTERACTION".equalsIgnoreCase(resumeMode)
                    || "SIDE_INTERACTION".equalsIgnoreCase(resumeMode)
                    || "CANONICAL_INTERACTION".equalsIgnoreCase(resumeMode);
        }
    }
}
