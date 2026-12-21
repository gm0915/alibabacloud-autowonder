package com.aliyun.autowonder.runtimeinstance;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.Collection;
import java.util.List;
import java.util.Date;

/** Managed-only DAO: gate schema/protocol before use. Control CAS never modifies execution ownership.
 * Acquisition of activeOperationId serializes lifecycle; caller must finish/reconcile and release it explicitly.
 * All page callers must supply a bounded positive limit and keep the returned final id as cursor.
 */
@Mapper
public interface RuntimeInstanceDao {
    RuntimeInstanceDO lockById(@Param("tenantId") Long tenantId, @Param("id") Long id);

    RuntimeInstanceDO findByInstallation(
            @Param("tenantId") Long tenantId, @Param("installationId") String installationId);
    void insert(RuntimeInstanceDO row);
    RuntimeInstanceDO findById(@Param("tenantId") Long tenantId, @Param("id") Long id);
    List<RuntimeInstanceDO> listByIds(@Param("tenantId") Long tenantId, @Param("ids") Collection<Long> ids);
    List<RuntimeInstanceDO> listByStatus(@Param("tenantId") Long tenantId, @Param("status") String status, @Param("afterId") long afterId, @Param("limit") int limit);
    int compareAndSetManagerEpoch(@Param("tenantId") Long tenantId, @Param("id") Long id, @Param("expectedEpoch") long expectedEpoch);
    int compareAndSetActiveOperation(@Param("tenantId") Long tenantId, @Param("id") Long id, @Param("managerEpoch") long managerEpoch, @Param("expectedOperationId") Long expectedOperationId, @Param("operationId") Long operationId);
    int updateState(@Param("row") RuntimeInstanceDO row, @Param("expectedEpoch") long expectedEpoch, @Param("expectedRevision") long expectedRevision);
    List<RuntimeInstanceDO> listByTenant(@Param("tenantId") Long tenantId, @Param("afterId") long afterId, @Param("limit") int limit);
}
