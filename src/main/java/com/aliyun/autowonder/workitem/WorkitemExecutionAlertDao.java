package com.aliyun.autowonder.workitem;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

@Mapper
public interface WorkitemExecutionAlertDao {

    /** Shared activation watermark; the first enabled run establishes it once for every instance. */
    void ensureActivation();

    WorkitemExecutionAlertWatermark watermark();

    /** Idempotent row creation so the locking read has a row to lock without a duplicate-key race. */
    void ensureState(@Param("tenantId") long tenantId, @Param("workitemId") long workitemId);

    WorkitemExecutionAlertStateDO findStateForUpdate(@Param("tenantId") long tenantId,
                                                     @Param("workitemId") long workitemId);

    int updateState(WorkitemExecutionAlertStateDO state);

    int insertFactIgnore(@Param("tenantId") long tenantId, @Param("workitemId") long workitemId,
                         @Param("dispatchId") Long dispatchId, @Param("source") String source,
                         @Param("sourceRevision") String sourceRevision,
                         @Param("conditionStatus") String conditionStatus,
                         @Param("sourceTime") Date sourceTime);

    WorkitemExecutionAlertFactDO findFactById(@Param("id") long id);

    List<WorkitemExecutionAlertFactDO> listPendingFacts(@Param("limit") int limit);

    int markFactProcessed(@Param("id") long id, @Param("notified") boolean notified);

    /**
     * 最近的未处理终态候选（新→旧）。已处理区间由状态账本排除，因此无需游标回绕；
     * 新候选因时间最新而总是落在首页，积压不会推迟其发现。
     */
    List<WorkitemExecutionAlertCandidate> listTerminalCandidates(@Param("activationTime") Date activationTime,
                                                                 @Param("limit") int limit);

    /** 最近的未处理停滞候选（停滞起点新→旧）；越过阈值的执行其停滞起点最接近 cutoff，优先被扫描。 */
    List<WorkitemExecutionAlertCandidate> listStalledCandidates(@Param("windowStart") Date windowStart,
                                                                @Param("cutoff") Date cutoff,
                                                                @Param("limit") int limit);

    /** 到期需要复核恢复的打开区间；按最近观测时间轮转，避免每轮重复写。 */
    List<WorkitemExecutionAlertCandidate> listOpenEpisodeCandidates(@Param("staleBefore") Date staleBefore,
                                                                    @Param("limit") int limit);

    List<Long> listLiveWorkitemIdsByStatusNodeAfter(@Param("statusNodeId") long statusNodeId,
                                                    @Param("afterId") long afterId,
                                                    @Param("limit") int limit);
}