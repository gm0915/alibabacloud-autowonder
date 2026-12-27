package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.executor.TokenService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.List;

/** Called under the instance row lock and the registration exchange transaction. */
@Service
public class RuntimeReinstallationReconciler {
    private final JdbcTemplate jdbc;
    private final TokenService tokens;
    public RuntimeReinstallationReconciler(JdbcTemplate jdbc,TokenService tokens) {this.jdbc=jdbc;this.tokens=tokens;}
    public void replaceIdleInstallation(RuntimeInstanceDO row,String installationId) {
        List<Long> bindings=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND is_deleted=0 ORDER BY id FOR UPDATE",Long.class,row.getTenantId(),row.getId());
        for(long id:bindings) {
            // A new installation cannot assume ownership of a running local/cloud execution.
            for(String table:List.of("dispatch","agent_conversation_turn")) {
                String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";
                String terminal=table.equals("dispatch")?"'SUCCEEDED','FAILED','TIMEOUT','CANCELED'":"'SUCCESS','FAILED','CANCELED'";
                if(!jdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND execution_epoch>0 AND status NOT IN ("+terminal+") LIMIT 1 FOR UPDATE",Long.class,row.getTenantId(),id).isEmpty())
                    throw BizException.keyed(ErrorCode.CONFLICT,"runtime.reinstallation.busy",null,"reinstallation blocked by unfinished execution ownership");
            }
        }
        for(long id:bindings) {
            var token=tokens.issue(id);
            if(jdbc.update("UPDATE executor SET worker_generation=worker_generation+1,token_ref=?,observed_config_version=NULL WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND is_deleted=0 AND worker_generation>0 AND worker_generation<9223372036854775807",token.getTokenRef(),row.getTenantId(),row.getId(),id)!=1)
                throw new IllegalStateException("reinstallation worker fence changed");
        }
        if(row.getActiveOperationId()!=null) {
            if(jdbc.update("UPDATE runtime_instance_operation SET phase='FAILED',finished_at=CURRENT_TIMESTAMP(3),op_version=op_version+1 WHERE workspace_id=? AND runtime_instance_id=? AND id=? AND finished_at IS NULL AND op_version<9223372036854775807",row.getTenantId(),row.getId(),row.getActiveOperationId())!=1)
                throw new IllegalStateException("reinstallation operation changed");
        }
        Long floor=jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM runtime_instance_operation WHERE workspace_id=? AND runtime_instance_id=?",Long.class,row.getTenantId(),row.getId());
        if(floor==null)throw new IllegalStateException("reinstallation operation boundary unavailable");
        if(jdbc.update("UPDATE runtime_instance SET installation_id=?,manager_epoch=manager_epoch+1,desired_revision=desired_revision+1,observed_revision=0,commit_revision=0,active_operation_id=NULL WHERE workspace_id=? AND id=? AND installation_id=? AND manager_epoch=? AND desired_revision=? AND lifecycle_state<>'DELETED' AND manager_epoch<9223372036854775807 AND desired_revision<9223372036854775807",installationId,row.getTenantId(),row.getId(),row.getInstallationId(),row.getManagerEpoch(),row.getDesiredRevision())!=1)
            throw new IllegalStateException("reinstallation source changed");
        row.setInstallationId(installationId);row.setManagerEpoch(Math.addExact(row.getManagerEpoch(),1));
        row.setDesiredRevision(Math.addExact(row.getDesiredRevision(),1));row.setActiveOperationId(null);
        row.setObservedRevision(0L);row.setCommitRevision(0L);
        row.setCapabilities("{\"reinstallationOperationFloor\":\""+floor+"\"}");
    }
}
