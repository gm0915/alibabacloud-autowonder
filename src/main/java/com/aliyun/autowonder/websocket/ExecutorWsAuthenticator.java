package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ExecutorWsAuthenticator {

    private static final Logger log = LoggerFactory.getLogger(ExecutorWsAuthenticator.class);

    private final ExecutorDao executorDao;
    private final TokenService tokenService;
    private com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate managedGate;
    @org.springframework.beans.factory.annotation.Autowired
    public void setManagedGate(com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate value) { managedGate=value; }

    public ExecutorWsAuthenticator(ExecutorDao executorDao, TokenService tokenService) {
        this.executorDao = executorDao;
        this.tokenService = tokenService;
    }

    public AuthResult authenticate(long executorId, String plainToken) { return authenticate(executorId,plainToken,null); }
    public AuthResult authenticate(long executorId, String plainToken, String generation) {
        ExecutorDO exec = executorDao.findById(executorId);
        if (exec == null || (exec.getIsDeleted() != null && exec.getIsDeleted() != 0)) {
            log.info("ws auth failed executorId={} reason=not_found_or_deleted", executorId);
            return AuthResult.fail();
        }
        if (!tokenService.validate(exec.getTokenRef(), plainToken)) {
            log.info("ws auth failed executorId={} reason=token_mismatch", executorId);
            return AuthResult.fail();
        }
        if(exec.getManagementMode()!=null && !"legacy".equals(exec.getManagementMode())) {
            try {
                if(managedGate==null) return AuthResult.fail();
                managedGate.requireMode(exec.getManagementMode());
                if(exec.getWorkerGeneration()==null || exec.getRuntimeInstanceId()==null || !Long.toString(exec.getWorkerGeneration()).equals(generation)) return AuthResult.fail();
                var result=AuthResult.success(exec.getId(),exec.getAgentId(),exec.getTenantId());
                result.managedPrincipal=new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(exec.getTenantId(),exec.getId(),exec.getRuntimeInstanceId(),exec.getWorkerGeneration(),exec.getTokenRef());
                return result;
            } catch(RuntimeException unavailable) { return AuthResult.fail(); }
        }
        log.info("ws auth ok executorId={} agentId={} tenantId={}", exec.getId(), exec.getAgentId(), exec.getTenantId());
        return AuthResult.success(exec.getId(), exec.getAgentId(), exec.getTenantId());
    }

    public boolean isCurrent(ExecutorSession session) {
        var row = executorDao.findById(session.getExecutorId());
        return row != null && (row.getIsDeleted() == null || row.getIsDeleted() == 0)
                && java.util.Objects.equals(row.getTenantId(), session.getTenantId())
                && java.util.Objects.equals(row.getAgentId(), session.getAgentId())
                && (session.getManagedPrincipal() == null || java.util.Objects.equals(row.getWorkerGeneration(), session.getManagedPrincipal().generation()));
    }

    @Getter
    public static class AuthResult {
        private com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal managedPrincipal;
        private final boolean success;
        private final long executorId;
        private final long agentId;
        private final long tenantId;

        private AuthResult(boolean success, long executorId, long agentId, long tenantId) {
            this.success = success;
            this.executorId = executorId;
            this.agentId = agentId;
            this.tenantId = tenantId;
        }

        static AuthResult success(long executorId, long agentId, long tenantId) {
            return new AuthResult(true, executorId, agentId, tenantId);
        }

        static AuthResult fail() {
            return new AuthResult(false, 0, 0, 0);
        }
    }
}
