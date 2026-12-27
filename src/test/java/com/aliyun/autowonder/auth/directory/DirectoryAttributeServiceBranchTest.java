package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDO;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

/** Branch coverage for attribute priority validation, conflict reasons and selective projection. */
class DirectoryAttributeServiceBranchTest {

    private static final class Fixture {
        final DirectoryAttributeDao dao = mock(DirectoryAttributeDao.class);
        final DirectoryConfigurationService configs = mock(DirectoryConfigurationService.class);
        final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
        final UserDao users = mock(UserDao.class);
        final UserCreationEvidenceDao evidence = mock(UserCreationEvidenceDao.class);
        final DirectoryAuditService audits = mock(DirectoryAuditService.class);
        final DirectoryReferenceDao references = mock(DirectoryReferenceDao.class);
        final DirectoryConfigurationDO row = new DirectoryConfigurationDO();
        final DirectoryAttributeService service;

        Fixture() {
            row.setSourceId(1L);
            row.setVersion(2L);
            when(configs.required(1L)).thenReturn(row);
            when(configs.config(row)).thenReturn(new LinkedHashMap<>());
            service = new DirectoryAttributeService(dao, configs, writes, users, evidence);
            ReflectionTestUtils.setField(service, "audits", audits);
            ReflectionTestUtils.setField(service, "references", references);
        }
    }

    @Test
    void priorityMustBeNumberWithinConfiguredBounds() {
        var f = new Fixture();
        when(f.configs.config(f.row)).thenReturn(Map.<String, Object>of("attributePriority", "high"));
        assertThrows(BizException.class, () -> f.service.apply(1L, 5L, Map.of()));

        when(f.configs.config(f.row))
                .thenReturn(Map.<String, Object>of("attributePriority", -10001));
        assertThrows(BizException.class, () -> f.service.apply(1L, 5L, Map.of()));

        when(f.configs.config(f.row))
                .thenReturn(Map.<String, Object>of("attributePriority", 10001));
        assertThrows(BizException.class, () -> f.service.apply(1L, 5L, Map.of()));

        when(f.configs.config(f.row))
                .thenReturn(Map.<String, Object>of("attributePriority", -10000));
        f.service.apply(1L, 5L, Map.of());

        when(f.configs.config(f.row))
                .thenReturn(Map.<String, Object>of("attributePriority", 10000));
        f.service.apply(1L, 5L, Map.of());

        when(f.configs.config(f.row)).thenReturn(new LinkedHashMap<>());
        f.service.apply(1L, 5L, Map.of());
        verifyNoInteractions(f.dao);
    }

    @Test
    void oversizeValuesConflictAndAuditWithoutTouchingUserProfile() {
        var f = new Fixture();
        when(f.configs.config(f.row)).thenReturn(Map.<String, Object>of("attributePriority", 7));

        f.service.apply(
                1L,
                5L,
                Map.of(
                        "nickname", "n".repeat(65),
                        "email", "e".repeat(129),
                        "phone", "p".repeat(33)));

        verify(f.dao).conflict(1L, 5L, "nickname", "VALUE_TOO_LONG");
        verify(f.dao).conflict(1L, 5L, "email", "VALUE_TOO_LONG");
        verify(f.dao).conflict(1L, 5L, "phone", "VALUE_TOO_LONG");
        verify(f.audits)
                .write(1L, 5L, 2L, "ATTRIBUTE_SKIPPED", "nickname", null, null, "VALUE_TOO_LONG");
        verify(f.audits, times(3))
                .write(
                        eq(1L),
                        eq(5L),
                        eq(2L),
                        eq("ATTRIBUTE_SKIPPED"),
                        anyString(),
                        isNull(),
                        isNull(),
                        eq("VALUE_TOO_LONG"));
        verify(f.dao, never()).contribute(any());
        verify(f.dao, never()).remove(anyLong(), anyLong(), anyString());
        verifyNoInteractions(f.users);
    }

    @Test
    void applyContributesAndProjectsAllProfileTargets() {
        var f = new Fixture();
        when(f.configs.config(f.row)).thenReturn(Map.<String, Object>of("attributePriority", 5));
        var user = user();
        when(f.users.lockById(5L)).thenReturn(user);
        var origin = new UserCreationEvidenceDO();
        origin.setCreationOrigin("DIRECTORY_SYNC");
        when(f.evidence.findByUserId(5L)).thenReturn(origin);
        when(f.dao.values(5L, "nickname"))
                .thenReturn(List.of(value("nickname", "Nick", 5)));
        when(f.dao.values(5L, "email")).thenReturn(List.of(value("email", "e@x.test", 5)));
        when(f.dao.values(5L, "phone")).thenReturn(List.of(value("phone", "123", 5)));

        f.service.apply(
                1L, 5L, Map.of("nickname", "Nick", "email", "e@x.test", "phone", "123"));

        var contributions = ArgumentCaptor.forClass(DirectoryAttributeValueDO.class);
        verify(f.dao, times(3)).contribute(contributions.capture());
        assertTrue(
                contributions.getAllValues().stream()
                        .allMatch(
                                v ->
                                        Long.valueOf(1L).equals(v.getSourceId())
                                                && Long.valueOf(5L).equals(v.getUserId())
                                                && Integer.valueOf(5).equals(v.getPriority())));
        verify(f.users).updateNickname(5L, "Nick");
        verify(f.users).updateEnterpriseEmail(5L, "e@x.test");
        verify(f.writes).phone(5L, "123");
        verify(f.dao, times(3)).project(any());
        verify(f.dao, times(3)).resolve(eq(1L), eq(5L), anyString());
        verify(f.audits, times(3))
                .write(
                        eq(1L),
                        eq(5L),
                        eq(2L),
                        eq("ATTRIBUTE_PROJECTED"),
                        anyString(),
                        isNull(),
                        anyString(),
                        eq("APPLIED"));
        verify(f.dao, never()).conflict(anyLong(), anyLong(), anyString(), anyString());
    }

    @Test
    void explicitNullRemovesContributionAndClearsProjectionWhenNoValueLeft() {
        var f = new Fixture();
        var user = user();
        user.setNickname("OldNick");
        user.setEnterpriseEmail("old@x.test");
        user.setPhone("999");
        when(f.users.lockById(5L)).thenReturn(user);
        when(f.dao.projection(5L, "nickname")).thenReturn(projection("nickname", "OldNick"));
        when(f.dao.projection(5L, "email")).thenReturn(projection("email", "old@x.test"));
        when(f.dao.projection(5L, "phone")).thenReturn(projection("phone", "999"));
        when(f.dao.values(5L, "nickname")).thenReturn(List.of());
        when(f.dao.values(5L, "email")).thenReturn(List.of());
        when(f.dao.values(5L, "phone")).thenReturn(List.of());
        var fields = new LinkedHashMap<String, Object>();
        fields.put("nickname", null);
        fields.put("email", null);
        fields.put("phone", null);

        f.service.apply(1L, 5L, fields);

        verify(f.dao).remove(1L, 5L, "nickname");
        verify(f.dao).remove(1L, 5L, "email");
        verify(f.dao).remove(1L, 5L, "phone");
        verify(f.users).updateNickname(5L, null);
        verify(f.users).updateEnterpriseEmail(5L, null);
        verify(f.writes).phone(5L, null);
        verify(f.dao, times(3)).clearProjection(eq(5L), anyString());
        verify(f.dao, times(3)).resolve(eq(1L), eq(5L), anyString());
        verify(f.dao, never()).project(any());
    }

    @Test
    void selectedNullAndNoExistingProjectionSkipsUserUpdateAndClear() {
        var f = new Fixture();
        var user = user();
        when(f.users.lockById(5L)).thenReturn(user);
        var origin = new UserCreationEvidenceDO();
        origin.setCreationOrigin("DIRECTORY_SYNC");
        when(f.evidence.findByUserId(5L)).thenReturn(origin);
        when(f.dao.values(5L, "nickname")).thenReturn(List.of());

        f.service.apply(1L, 5L, Map.of("nickname", "New"));

        verify(f.audits)
                .write(1L, 5L, 2L, "ATTRIBUTE_PROJECTED", "nickname", null, null, "APPLIED");
        verify(f.users, never()).updateNickname(anyLong(), anyString());
        verify(f.dao, never()).clearProjection(anyLong(), anyString());
        verify(f.dao, never()).resolve(anyLong(), anyLong(), anyString());
        verify(f.dao, never()).project(any());
    }

    @Test
    void missingUserDuringSelectionStopsBeforeConflictOrProjection() {
        var f = new Fixture();
        when(f.users.lockById(5L)).thenReturn(null);

        f.service.apply(1L, 5L, Map.of("phone", "123"));

        verify(f.dao).contribute(any());
        verify(f.users).lockById(5L);
        verify(f.dao, never()).conflict(anyLong(), anyLong(), anyString(), anyString());
        verify(f.dao, never()).project(any());
        verify(f.dao, never()).resolve(anyLong(), anyLong(), anyString());
        verifyNoInteractions(f.audits);
    }

    @Test
    void manualProjectionMismatchSkipsWithAuditRecord() {
        var f = new Fixture();
        var user = user();
        user.setNickname("Manual");
        when(f.users.lockById(5L)).thenReturn(user);
        when(f.dao.projection(5L, "nickname")).thenReturn(projection("nickname", "Old"));

        f.service.apply(1L, 5L, Map.of("nickname", "New"));

        verify(f.dao).conflict(1L, 5L, "nickname", "MANUAL_OWNERSHIP");
        verify(f.audits)
                .write(
                        1L,
                        5L,
                        2L,
                        "ATTRIBUTE_SKIPPED",
                        "nickname",
                        null,
                        null,
                        "MANUAL_OWNERSHIP");
        verify(f.users, never()).updateNickname(anyLong(), anyString());
        verify(f.dao, never()).resolve(anyLong(), anyLong(), anyString());
    }

    @Test
    void missingCreationEvidenceBlocksNonEmailButAllowsEmailProjection() {
        var f = new Fixture();
        var user = user();
        when(f.users.lockById(5L)).thenReturn(user);
        when(f.evidence.findByUserId(5L)).thenReturn(null);

        f.service.apply(1L, 5L, Map.of("nickname", "New"));
        verify(f.dao).conflict(1L, 5L, "nickname", "MANUAL_OWNERSHIP");
        verify(f.audits)
                .write(
                        1L,
                        5L,
                        2L,
                        "ATTRIBUTE_SKIPPED",
                        "nickname",
                        null,
                        null,
                        "MANUAL_OWNERSHIP");

        var foreign = new UserCreationEvidenceDO();
        foreign.setCreationOrigin("SELF_REGISTERED");
        when(f.evidence.findByUserId(5L)).thenReturn(foreign);
        f.service.apply(1L, 5L, Map.of("phone", "123"));
        verify(f.dao, times(2))
                .conflict(anyLong(), anyLong(), anyString(), eq("MANUAL_OWNERSHIP"));

        when(f.dao.values(5L, "email")).thenReturn(List.of());
        f.service.apply(1L, 5L, Map.of("email", "e@x.test"));
        verify(f.dao, never()).conflict(anyLong(), anyLong(), eq("email"), anyString());
        verify(f.audits)
                .write(1L, 5L, 2L, "ATTRIBUTE_PROJECTED", "email", null, null, "APPLIED");
    }

    @Test
    void equalPriorityConflictAuditsAndBlocksProjection() {
        var f = new Fixture();
        when(f.users.lockById(5L)).thenReturn(user());
        when(f.dao.values(5L, "email"))
                .thenReturn(
                        List.of(
                                value("email", "one@x.test", 1),
                                value("email", "two@x.test", 1)));

        f.service.apply(1L, 5L, Map.of("email", "one@x.test"));

        verify(f.dao).conflict(1L, 5L, "email", "EQUAL_PRIORITY");
        verify(f.audits)
                .write(
                        1L,
                        5L,
                        2L,
                        "ATTRIBUTE_CONFLICT",
                        "email",
                        null,
                        null,
                        "EQUAL_PRIORITY");
        verify(f.users, never()).updateEnterpriseEmail(anyLong(), anyString());
        verify(f.dao, never()).project(any());
    }

    @Test
    void lowerPriorityCandidateStopsScanAndWinsSelectedValue() {
        var f = new Fixture();
        var user = user();
        when(f.users.lockById(5L)).thenReturn(user);
        var origin = new UserCreationEvidenceDO();
        origin.setCreationOrigin("DIRECTORY_SYNC");
        when(f.evidence.findByUserId(5L)).thenReturn(origin);
        when(f.dao.values(5L, "nickname"))
                .thenReturn(
                        List.of(
                                value("nickname", "High", 2),
                                value("nickname", "Low", 1)));

        f.service.apply(1L, 5L, Map.of("nickname", "High"));

        verify(f.dao, never()).conflict(anyLong(), anyLong(), anyString(), anyString());
        verify(f.users).updateNickname(5L, "High");
        verify(f.dao).project(argThat(v -> "High".equals(v.getValue())));
        verify(f.dao).resolve(1L, 5L, "nickname");
    }

    @Test
    void releaseRemovesAllContributionsAndProjectsFallbackPerTarget() {
        var f = new Fixture();
        var user = user();
        user.setNickname("OldNick");
        user.setEnterpriseEmail("old@x.test");
        user.setPhone("999");
        when(f.users.lockById(5L)).thenReturn(user);
        when(f.dao.projection(5L, "nickname")).thenReturn(projection("nickname", "OldNick"));
        when(f.dao.projection(5L, "email")).thenReturn(projection("email", "old@x.test"));
        when(f.dao.projection(5L, "phone")).thenReturn(projection("phone", "999"));
        when(f.dao.values(5L, "nickname")).thenReturn(List.of());
        when(f.dao.values(5L, "email")).thenReturn(List.of());
        when(f.dao.values(5L, "phone")).thenReturn(List.of());

        f.service.release(1L, 5L);

        verify(f.dao, times(3)).remove(eq(1L), eq(5L), anyString());
        verify(f.users).updateNickname(5L, null);
        verify(f.users).updateEnterpriseEmail(5L, null);
        verify(f.writes).phone(5L, null);
        verify(f.dao, times(3)).clearProjection(eq(5L), anyString());
        verify(f.dao, times(3)).resolve(eq(1L), eq(5L), anyString());
    }

    @Test
    void releaseStopsWhenUserNoLongerExists() {
        var f = new Fixture();
        when(f.users.lockById(5L)).thenReturn(null);

        f.service.release(1L, 5L);

        verify(f.dao, times(3)).remove(eq(1L), eq(5L), anyString());
        verify(f.dao, never()).projection(anyLong(), anyString());
        verify(f.dao, never()).clearProjection(anyLong(), anyString());
        verify(f.dao, never()).resolve(anyLong(), anyLong(), anyString());
        verifyNoInteractions(f.audits);
    }

    @Test
    void conflictsMergesDaoConflictsWithUnresolvedReferences() {
        var f = new Fixture();
        when(f.dao.conflicts(1L)).thenReturn(List.of(Map.<String, Object>of("id", 1)));
        when(f.references.list(1L)).thenReturn(List.of(Map.<String, Object>of("id", 2)));

        assertEquals(2, f.service.conflicts(1L).size());

        ReflectionTestUtils.setField(f.service, "references", null);
        assertEquals(1, f.service.conflicts(1L).size());
    }

    @Test
    void fitsChecksTargetSpecificCodePointLimits() {
        assertTrue(DirectoryAttributeService.fits("nickname", null));
        assertTrue(DirectoryAttributeService.fits("nickname", "😀".repeat(64)));
        assertFalse(DirectoryAttributeService.fits("nickname", "😀".repeat(65)));
        assertTrue(DirectoryAttributeService.fits("phone", "1".repeat(32)));
        assertFalse(DirectoryAttributeService.fits("phone", "1".repeat(33)));
        assertTrue(DirectoryAttributeService.fits("email", "e".repeat(128)));
        assertFalse(DirectoryAttributeService.fits("email", "e".repeat(129)));
        assertFalse(DirectoryAttributeService.fits("unknown", "x"));
        assertTrue(DirectoryAttributeService.fits("nickname", ""));
    }

    private static UserDO user() {
        var user = new UserDO();
        user.setId(5L);
        user.setIsAdmin(0);
        user.setIsDeleted(0);
        user.setStatus(0);
        return user;
    }

    private static DirectoryAttributeValueDO value(String target, String text, int priority) {
        var value = new DirectoryAttributeValueDO();
        value.setSourceId(1L);
        value.setUserId(5L);
        value.setTarget(target);
        value.setValue(text);
        value.setPriority(priority);
        return value;
    }

    private static DirectoryAttributeValueDO projection(String target, String text) {
        var value = value(target, text, 0);
        value.setSourceId(1L);
        return value;
    }
}
