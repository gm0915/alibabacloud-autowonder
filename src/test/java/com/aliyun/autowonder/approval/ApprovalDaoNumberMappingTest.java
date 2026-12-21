package com.aliyun.autowonder.approval;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Connector/J returns UNSIGNED BIGINT as BigInteger, unlike the H2 driver. */
class ApprovalDaoNumberMappingTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ResultSet result = mock(ResultSet.class);
    private final ApprovalDao dao = new ApprovalDao(jdbc);
    private static final long ID = 1_796_996_781_661_566L;

    @Test
    @SuppressWarnings("unchecked")
    void publishedPolicyAcceptsUnsignedCreatorId() throws Exception {
        when(result.getObject("created_by")).thenReturn(BigInteger.valueOf(ID));
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong());
        assertEquals(ID, dao.findPublished(1L).createdBy());
    }

    @Test
    @SuppressWarnings("unchecked")
    void chiefSourceAcceptsUnsignedIdsAndLegacyNullVersion() throws Exception {
        when(result.getObject("chief_agent_id")).thenReturn(BigInteger.valueOf(ID));
        when(result.getObject("chief_agent_version_id")).thenReturn(BigInteger.valueOf(ID + 1), null);
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong());
        assertEquals(ID, dao.findClassification(1L).chiefAgentId());
        assertNull(dao.findClassification(1L).chiefAgentVersionId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void executorConfigurationAcceptsDriverNumberTypes() throws Exception {
        when(result.getObject("runtime_instance_id")).thenReturn(BigInteger.valueOf(ID));
        when(result.getObject("config_version")).thenReturn(BigInteger.valueOf(68));
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong(), anyLong());
        ApprovalDao.ExecutorRef row = dao.executorRef(1L, 2L);
        assertEquals(ID, row.runtimeInstanceId());
        assertEquals(68, row.configVersion());
    }

    @Test
    @SuppressWarnings("unchecked")
    void assignmentReferencesAcceptUnsignedIdsAndNulls() throws Exception {
        when(result.getObject("assignee_ref")).thenReturn(BigInteger.valueOf(ID));
        when(result.getObject("assign_operator_id")).thenReturn(BigInteger.valueOf(ID + 1));
        when(result.getObject("sdlc_id")).thenReturn(BigInteger.valueOf(ID + 2));
        when(result.getObject("current_step_id")).thenReturn(null);
        doAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(result, 0)))
                .when(jdbc).query(anyString(), any(RowMapper.class), anyLong(), anyLong());
        ApprovalDao.WorkitemAssignment row = dao.workitemAssignment(1L, 2L);
        assertEquals(ID, row.assigneeRef());
        assertEquals(ID + 1, row.assignOperatorId());
        assertEquals(ID + 2, row.sdlcId());
        assertNull(row.currentStepId());
    }
}
