package com.aliyun.autowonder.runtimeinstance;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;
import java.util.Date;

/** Durable request idempotency/phase CAS, separate from binding/task identity.
 * Caller runs insert + active-operation acquisition in one transaction and reconciles duplicate requestId.
 * Target and frozen inventory are immutable after insert. Retention walks (finishedAt,id) by tenant;
 * consumers must retain referenced active operations/receipts and apply their configured retention policy.
 */
@Mapper
public interface RuntimeInstanceOperationDao {
    RuntimeInstanceOperationDO findById(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId, @Param("id") Long id);
    RuntimeInstanceOperationDO findLatestCommittedUpgrade(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId);
    RuntimeInstanceOperationDO findLatestCommittedStop(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId);
    Long findLatestId(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId);
    void insert(RuntimeInstanceOperationDO row);
    RuntimeInstanceOperationDO findByRequest(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId, @Param("requestId") String requestId);
    int updatePhase(@Param("row") RuntimeInstanceOperationDO row, @Param("expectedVersion") long expectedVersion, @Param("expectedPhase") String expectedPhase);
    List<RuntimeInstanceOperationDO> listFinishedBefore(@Param("tenantId") Long tenantId, @Param("before") Date before, @Param("afterFinishedAt") Date afterFinishedAt, @Param("afterId") long afterId, @Param("limit") int limit);
    List<RuntimeInstanceOperationDO> listByInstance(@Param("tenantId") Long tenantId, @Param("runtimeInstanceId") Long runtimeInstanceId, @Param("afterId") long afterId, @Param("limit") int limit);
}
