package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.conversation.AgentConversationService;
import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImRouteSnapshot;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomInboxTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setPurpose("NOTIFY");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        config.setRouteVersion(2L);
        return config;
    }

    private static WecomBinding binding() {
        WecomBinding binding = new WecomBinding();
        binding.setId(1L);
        binding.setTenantId(1L);
        binding.setPlatformConfigId(9L);
        binding.setGroupId("wr-1");
        binding.setAgentId(7L);
        binding.setStatus("ENABLED");
        binding.setRouteVersion(3L);
        return binding;
    }

    private static WecomProtocol.Inbound message() {
        return new WecomProtocol.Inbound("m1", "wr-1", "group", "u1", "@Bot hello",
                1730000000000L);
    }

    @SuppressWarnings("unchecked")
    private static WecomInbox inbox(JdbcTemplate jdbc, WecomBindingDao bindings,
                                    ImChannelAdmissionService admission) {
        return new WecomInbox(jdbc, new ObjectMapper(), bindings,
                mock(AgentConversationService.class), admission,
                mock(PlatformImChannelConfigService.class));
    }

    @Test
    void persistsOneAdmittedGroupMessageWithARouteSnapshot() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any()))
                .thenReturn(0);
        when(bindings.findSharedByConfigAndGroup(9L, "wr-1")).thenReturn(binding());
        when(admission.admit(eq("WECOM"), any(Instant.class), any()))
                .thenAnswer(invocation -> {
                    ImChannelAdmissionService.ReceiptWriter writer = invocation.getArgument(2);
                    ImChannelAdmissionService.Context context =
                            new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                                    Instant.now(), config());
                    if (writer.alreadyReceived(context)) {
                        return new ImChannelAdmissionService.Result(
                                ImChannelAdmissionService.Decision.DUPLICATE, "duplicate", null);
                    }
                    ImRouteSnapshot snapshot = writer.persist(context);
                    return new ImChannelAdmissionService.Result(
                            ImChannelAdmissionService.Decision.ACCEPTED, "accepted", snapshot);
                });

        inbox(jdbc, bindings, admission).accept(config(), message(), "hello");

        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith(
                        "INSERT INTO wecom_message_inbox"),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void duplicateAndUnboundMessagesAreNotPersisted() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any()))
                .thenReturn(1);
        when(admission.admit(eq("WECOM"), any(), any())).thenAnswer(invocation -> {
            ImChannelAdmissionService.ReceiptWriter writer = invocation.getArgument(2);
            ImChannelAdmissionService.Context context =
                    new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                            Instant.now(), config());
            return writer.alreadyReceived(context)
                    ? new ImChannelAdmissionService.Result(
                            ImChannelAdmissionService.Decision.DUPLICATE, "duplicate", null)
                    : new ImChannelAdmissionService.Result(
                            ImChannelAdmissionService.Decision.ACCEPTED, "accepted", null);
        });

        inbox(jdbc, bindings, admission).accept(config(), message(), "hello");

        verify(bindings, never()).findSharedByConfigAndGroup(any(), any());
        verify(jdbc, never()).update(org.mockito.ArgumentMatchers.startsWith(
                "INSERT INTO wecom_message_inbox"),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    private static void stubDrainRow(JdbcTemplate jdbc, String receipt, String payload) {
        when(jdbc.update(anyString(), any(), any(), any())).thenReturn(1);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any())).thenReturn(1);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class)))
                .thenAnswer(invocation -> {
                    org.springframework.jdbc.core.RowMapper<?> mapper = invocation.getArgument(1);
                    java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
                    when(rs.getLong("id")).thenReturn(1L);
                    when(rs.getLong("binding_id")).thenReturn(1L);
                    when(rs.getLong("tenant_id")).thenReturn(1L);
                    when(rs.getLong("agent_id")).thenReturn(7L);
                    when(rs.getLong("platform_config_id")).thenReturn(9L);
                    when(rs.getString("group_id")).thenReturn("wr-1");
                    when(rs.getString("message_id")).thenReturn("m1");
                    when(rs.getString("payload")).thenReturn(payload);
                    when(rs.getString("receipt_context")).thenReturn(receipt);
                    when(rs.getInt("attempts")).thenReturn(0);
                    return List.of(mapper.mapRow(rs, 0));
                });
    }

    @Test
    void nullOrBlankInboundPayloadsAreRejected() {
        var inbox = inbox(mock(JdbcTemplate.class), mock(WecomBindingDao.class),
                mock(ImChannelAdmissionService.class));

        assertFalse(inbox.accept(null, message(), "hello"));
        assertFalse(inbox.accept(config(), null, "hello"));
        assertFalse(inbox.accept(config(), message(), null));
        assertFalse(inbox.accept(config(), message(), "  "));
    }

    @Test
    void persistRejectsChangedOrDisabledRoutesAndDuplicateReceiptsStayAcknowledged() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        ImChannelAdmissionService admission = mock(ImChannelAdmissionService.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any(), any())).thenReturn(0);
        when(bindings.findSharedByConfigAndGroup(9L, "wr-1")).thenReturn(null);
        when(admission.admit(eq("WECOM"), any(), any())).thenAnswer(invocation -> {
            ImChannelAdmissionService.ReceiptWriter writer = invocation.getArgument(2);
            var missing = new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                    Instant.now(), null);
            assertNull(writer.persist(missing));
            var disabledConfig = config();
            disabledConfig.setEnabled(0);
            var disabled = new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                    Instant.now(), disabledConfig);
            assertNull(writer.persist(disabled));
            var otherConfig = config();
            otherConfig.setId(88L);
            var other = new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                    Instant.now(), otherConfig);
            assertNull(writer.persist(other));
            var mismatch = config();
            mismatch.setRouteVersion(99L);
            var versionChanged = new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                    Instant.now(), mismatch);
            assertNull(writer.persist(versionChanged));
            var current = new ImChannelAdmissionService.Context("WECOM", "WECOM", 1L,
                    Instant.now(), config());
            assertNull(writer.persist(current));
            return new ImChannelAdmissionService.Result(
                    ImChannelAdmissionService.Decision.DUPLICATE, "duplicate", null);
        });

        assertTrue(inbox(jdbc, bindings, admission).accept(config(), message(), "hello"));

        verify(bindings, org.mockito.Mockito.times(1)).findSharedByConfigAndGroup(9L, "wr-1");
        verify(jdbc, never()).update(org.mockito.ArgumentMatchers.startsWith(
                        "INSERT INTO wecom_message_inbox"),
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void drainSubmitsTheAdmittedTurnAndMarksItDone() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        AgentConversationService conversations = mock(AgentConversationService.class);
        ObjectMapper json = new ObjectMapper();
        ImRouteSnapshot snapshot = ImRouteSnapshot.shared("WECOM", 1L, 9L, 3L, 2L, 1L, 7L,
                "wr-1", 1L, 1730000000000L);
        stubDrainRow(jdbc,
                json.writeValueAsString(snapshot),
                "{\"content\":\"hello\",\"userId\":\"u1\"}");
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());

        WecomInbox inbox = new WecomInbox(jdbc, json, bindings, conversations,
                mock(ImChannelAdmissionService.class), imConfigs);
        inbox.drain();

        verify(conversations).submitTurn(eq(1L), eq(7L), eq("WECOM"), eq("wr-1"), eq("hello"),
                eq("m1"), anyString());
        verify(bindings).health(eq(binding()), org.mockito.ArgumentMatchers.isNull());
        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith(
                        "UPDATE wecom_message_inbox SET status=?"),
                eq("DONE"), org.mockito.ArgumentMatchers.isNull(),
                any(java.sql.Timestamp.class), eq(1L), eq(1));
    }

    @Test
    void drainDiscardsMessagesWhoseRouteChanged() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        AgentConversationService conversations = mock(AgentConversationService.class);
        ObjectMapper json = new ObjectMapper();
        ImRouteSnapshot snapshot = ImRouteSnapshot.shared("WECOM", 1L, 9L, 3L, 2L, 1L, 7L,
                "wr-1", 1L, 1730000000000L);
        stubDrainRow(jdbc, json.writeValueAsString(snapshot),
                "{\"content\":\"hello\"}");
        when(bindings.find(1L, 1L)).thenReturn(null);

        new WecomInbox(jdbc, json, bindings, conversations,
                mock(ImChannelAdmissionService.class), imConfigs).drain();

        verify(conversations, never()).submitTurn(any(), any(), anyString(), anyString(),
                anyString(), anyString(), anyString());
        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith(
                        "UPDATE wecom_message_inbox SET status=?"),
                eq("DONE"), eq("路由已变更，消息未处理"),
                any(java.sql.Timestamp.class), eq(1L), eq(1));
    }

    @Test
    void drainRetriesAfterATurnSubmissionFailure() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WecomBindingDao bindings = mock(WecomBindingDao.class);
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        AgentConversationService conversations = mock(AgentConversationService.class);
        ObjectMapper json = new ObjectMapper();
        ImRouteSnapshot snapshot = ImRouteSnapshot.shared("WECOM", 1L, 9L, 3L, 2L, 1L, 7L,
                "wr-1", 1L, 1730000000000L);
        stubDrainRow(jdbc, json.writeValueAsString(snapshot),
                "{\"content\":\"hello\"}");
        when(bindings.find(1L, 1L)).thenReturn(binding());
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        org.mockito.Mockito.doThrow(new IllegalStateException("executor down"))
                .when(conversations).submitTurn(any(), any(), anyString(), anyString(),
                        anyString(), anyString(), anyString());

        new WecomInbox(jdbc, json, bindings, conversations,
                mock(ImChannelAdmissionService.class), imConfigs).drain();

        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith(
                        "UPDATE wecom_message_inbox SET status=?"),
                eq("PENDING"), eq("群消息处理失败"),
                any(java.sql.Timestamp.class), eq(1L), eq(1));
    }
}
