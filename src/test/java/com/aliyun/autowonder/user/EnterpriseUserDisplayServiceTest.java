package com.aliyun.autowonder.user;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDO;
import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EnterpriseUserDisplayServiceTest {
    private final EnterpriseUserDisplayDao profiles = mock(EnterpriseUserDisplayDao.class);
    private final FederatedIdentityDao identities = mock(FederatedIdentityDao.class);
    private final UserDao users = mock(UserDao.class);
    private final EnterpriseUserDisplayService service = new EnterpriseUserDisplayService(profiles, identities, users);

    @Test
    void existingLdapRawUidDisplaysImmediatelyWithoutChangingTheLocalAccount() {
        var user = user();
        when(profiles.directoryProfiles(List.of(1L)))
                .thenReturn(List.of(directory(10L, "LDAP", "{\"UID\":[\"  alice  \"]}", 0)));

        var display = service.resolve(List.of(user)).get(1L);

        assertEquals("alice", display.username());
        assertEquals("alice@corp.test", display.email());
        assertTrue(display.enterpriseIdentity());
        assertEquals("dir_internal", user.getUsername());
        assertEquals("recovery@local.test", user.getEmail());
        verify(users, never()).insert(any());
        verify(users, never()).updateEmail(any(), any());
    }

    @Test
    void standardUsernamePathsCoverEverySupportedDirectorySource() {
        for (var fixture : List.of(
                List.of("AD", "{\"sAMAccountName\":\"alice\"}"),
                List.of("AD", "{\"userPrincipalName\":[\"alice\"]}"),
                List.of("SCIM", "{\"userName\":\"alice\"}"),
                List.of("DINGTALK", "{\"userName\":\"alice\"}"),
                List.of("WECOM", "{\"username\":\"alice\"}"),
                List.of("FEISHU", "{\"loginName\":\"alice\"}"))) {
            when(profiles.directoryProfiles(List.of(1L)))
                    .thenReturn(List.of(directory(10L, fixture.get(0), fixture.get(1), 0)));
            assertEquals("alice", service.resolve(List.of(user())).get(1L).username(), fixture.get(0));
        }
    }

    @Test
    void missingAmbiguousOrMalformedUsernamesFallBackToThePlatformAccount() {
        for (String raw : List.of("{}", "not json", "{\"uid\":[\"alice\",\"bob\"]}",
                "{\"uid\":\"  \"}", "{\"uid\":\"bad\\nname\"}")) {
            when(profiles.directoryProfiles(List.of(1L))).thenReturn(List.of(directory(10L, "LDAP", raw, 0)));
            assertEquals("dir_internal", service.resolve(List.of(user())).get(1L).username());
        }
    }

    @Test
    void theProjectedOwnerWinsBeforeSourcePriorityAndEqualPriorityConflictsRemainUnselected() {
        var first = directory(10L, "LDAP", "{\"uid\":\"owner\"}", 0);
        var second = directory(20L, "LDAP", "{\"uid\":\"other\"}", 100);
        first.setNicknameSourceId(10L);
        second.setNicknameSourceId(10L);
        when(profiles.directoryProfiles(List.of(1L))).thenReturn(List.of(first, second));
        assertEquals("owner", service.resolve(List.of(user())).get(1L).username());

        first.setNicknameSourceId(null);
        second.setNicknameSourceId(null);
        assertEquals("other", service.resolve(List.of(user())).get(1L).username());
        second.setConfigJson("{\"attributePriority\":0}");
        assertEquals("dir_internal", service.resolve(List.of(user())).get(1L).username());
    }

    @Test
    void enterpriseEmailAbsenceNeverFallsBackToTheLocalRecoveryEmail() {
        var user = user();
        user.setEnterpriseEmail(null);
        when(profiles.directoryProfiles(List.of(1L)))
                .thenReturn(List.of(directory(10L, "LDAP", "{\"uid\":\"alice\",\"mail\":\"unmapped@corp.test\"}", 0)));
        assertNull(service.resolve(List.of(user)).get(1L).email());
    }

    @Test
    void jitAndAlreadyBoundUsersUseTheStoredExternalClaimAndIdentityEmail() {
        var user = user();
        user.setEnterpriseEmail(null);
        var identity = identity("claim-alice", "alice@idp.test");
        when(identities.listByUsers(List.of(1L))).thenReturn(List.of(identity));
        var display = service.resolve(List.of(user)).get(1L);
        assertEquals("claim-alice", display.username());
        assertEquals("alice@idp.test", display.email());
        assertTrue(display.enterpriseIdentity());
        identity.setExternalUsername(null);
        identity.setEmail(null);
        assertEquals("dir_internal", service.resolve(List.of(user)).get(1L).username());
        assertNull(service.resolve(List.of(user)).get(1L).email());
    }

    @Test
    void stableNativeIdsAreNotUsedAsUsernames() {
        for (String type : List.of("DINGTALK", "WECOM", "FEISHU")) {
            when(profiles.directoryProfiles(List.of(1L))).thenReturn(List.of(
                    directory(10L, type, "{\"userid\":\"stable-id\",\"user_id\":\"stable-id\"}", 0)));
            assertEquals("dir_internal", service.resolve(List.of(user())).get(1L).username());
        }
    }

    @Test
    void conflictingSsoIdentitiesDoNotChooseAnArbitraryUsernameOrEmail() {
        var user = user();
        user.setEnterpriseEmail(null);
        when(identities.listByUsers(List.of(1L)))
                .thenReturn(List.of(identity("alice", "one@corp.test"), identity("bob", "two@corp.test")));
        var display = service.resolve(List.of(user)).get(1L);
        assertEquals("dir_internal", display.username());
        assertNull(display.email());
    }

    @Test
    void localAndDeletedAccountsKeepTheirExistingDisplayContract() {
        var user = user();
        assertEquals(new EnterpriseUserDisplayService.Display("dir_internal", "recovery@local.test", false),
                service.resolve(List.of(user)).get(1L));
        user.setIsDeleted(1);
        user.setDeletedUsername("original");
        user.setDeletedEmail("original@local.test");
        assertEquals(new EnterpriseUserDisplayService.Display("original", "original@local.test", false),
                service.resolve(List.of(user)).get(1L));
    }

    @Test
    void searchOnlyAcceptsSelectedDisplayValuesInsteadOfHiddenSourceAliases() {
        var first = directory(10L, "LDAP", "{\"uid\":\"alice\"}", 10);
        var second = directory(20L, "LDAP", "{\"uid\":\"hidden-alias\"}", 0);
        when(profiles.candidateUserIds(any())).thenReturn(List.of(1L));
        var user = user();
        user.setEnterpriseEmail("visible@corp.test");
        when(users.listByIdsIncludingDeleted(List.of(1L))).thenReturn(List.of(user));
        when(profiles.directoryProfiles(List.of(1L))).thenReturn(List.of(first, second));
        assertEquals(List.of(), service.searchUserIds("hidden-alias"));
        assertEquals(List.of(1L), service.searchUserIds("ALICE"));
        assertEquals(List.of(), service.searchUserIds("recovery@local.test"));
        assertEquals(List.of(1L), service.searchUserIds("visible@corp.test"));
        second.setConfigJson("{\"attributePriority\":10}");
        assertEquals(List.of(), service.searchUserIds("alice"));
    }

    private static UserDO user() {
        var user = new UserDO();
        user.setId(1L);
        user.setUsername("dir_internal");
        user.setEmail("recovery@local.test");
        user.setEnterpriseEmail("alice@corp.test");
        user.setIsDeleted(0);
        return user;
    }

    private static EnterpriseUserDisplayDao.DirectoryProfile directory(Long id, String type, String raw, int priority) {
        var row = new EnterpriseUserDisplayDao.DirectoryProfile();
        row.setUserId(1L);
        row.setSourceId(id);
        row.setSourceType(type);
        row.setAttributesJson(raw);
        row.setConfigJson("{\"attributePriority\":" + priority + "}");
        return row;
    }

    private static FederatedIdentityDO identity(String username, String email) {
        var identity = new FederatedIdentityDO();
        identity.setUserId(1L);
        identity.setExternalUsername(username);
        identity.setEmail(email);
        return identity;
    }
}
