package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.naming.NamingEnumeration;
import javax.naming.directory.BasicAttribute;
import javax.naming.directory.BasicAttributes;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.BasicControl;
import javax.naming.ldap.Control;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.PagedResultsResponseControl;

class LdapDirectoryPullServiceCoverageTest {

    @Test
    void guidAndRelationHelpersCoverLengthValidationAndFields() {
        assertThrows(
                RuntimeException.class, () -> LdapDirectoryPullService.guid(new byte[15]));
        assertThrows(
                RuntimeException.class, () -> LdapDirectoryPullService.guid(new byte[17]));
        var relation = LdapDirectoryPullService.relation("USER", "u1", "g1", 1);
        assertEquals("USER", relation.getOwnerType());
        assertEquals("u1", relation.getOwnerExternalId());
        assertEquals("MEMBER_OF", relation.getRelationType());
        assertEquals("g1", relation.getTargetExternalId());
        assertEquals(1, relation.getIsPrimary());
    }

    @Test
    void pullRejectsMissingUrlUnsupportedSchemeHostUserInfoQueryFragmentAndPath() {
        var service = new LdapDirectoryPullService();
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("LDAP");
        for (Map<String, Object> config :
                List.<Map<String, Object>>of(
                        Map.of(),
                        Map.of("url", "http://ldap.example.test"),
                        Map.of("url", "ldap:///dc=example"),
                        Map.of("url", "ldap://user@ldap.example.test"),
                        Map.of("url", "ldap://ldap.example.test?scope=sub"),
                        Map.of("url", "ldap://ldap.example.test#fragment"),
                        Map.of("url", "ldap://ldap.example.test/dc=example"),
                        Map.of("url", "ldaps://ldap.example.test"))) {
            assertThrows(
                    RuntimeException.class,
                    () -> service.pull(source, config, "secret"),
                    "expected rejection for " + config);
        }
    }

    @Test
    void pullDiscardsStagedPagesAndRetriesOnceOnResumedNamingFailure() {
        var service = new LdapDirectoryPullService();
        var pages = mock(DirectoryPageStore.class);
        ReflectionTestUtils.setField(service, "pages", pages);
        @SuppressWarnings("unchecked")
        ThreadLocal<Boolean> resumed =
                (ThreadLocal<Boolean>)
                        ReflectionTestUtils.getField(LdapDirectoryPullService.class, "RESUMED");
        resumed.set(true);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("LDAP");
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            service.pull(
                                    source,
                                    Map.of("url", "ldaps://127.0.0.1:1", "bindDn", "cn=admin"),
                                    "secret"));
            verify(pages).discardCurrent();
            // The recursive retry does not keep the resumed flag.
            verify(pages, times(1)).discardCurrent();
        } finally {
            resumed.remove();
        }
    }

    @Test
    void windowRejectsUnsupportedModeAndHandlesFullModeWatermarkValidity() throws Exception {
        var service = new LdapDirectoryPullService();
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("LDAP");
        var context = mock(InitialLdapContext.class);
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service,
                                "window",
                                context,
                                source,
                                Map.of(
                                        "url",
                                        "ldaps://ldap.example.test",
                                        "incrementalMode",
                                        "SID"),
                                false));

        var root = new BasicAttributes(true);
        root.put("currentTime", "20240101000000Z");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
        Object full =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://ldap.example.test", "incrementalMode", "FULL"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(full, "incremental"));
        assertEquals(
                "(objectClass=person)",
                ReflectionTestUtils.invokeMethod(full, "filter", "(objectClass=person)"));
        assertEquals(
                "20240101000000Z", ReflectionTestUtils.invokeMethod(full, "watermark"));
        assertTrue(
                ReflectionTestUtils.invokeMethod(full, "cursorJson").toString()
                        .contains("20240101000000Z"));

        var invalidRoot = new BasicAttributes(true);
        invalidRoot.put("currentTime", "not-a-timestamp");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(invalidRoot);
        Object invalid =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of(
                                "url",
                                "ldaps://ldap.example.test",
                                "incrementalMode",
                                "TIMESTAMP"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(invalid, "incremental"));
        assertNull(ReflectionTestUtils.invokeMethod(invalid, "watermark"));
        assertNull(ReflectionTestUtils.invokeMethod(invalid, "cursorJson"));
    }

    @Test
    void windowUsnValidationAndAdServiceNameInvocationIdHandling() throws Exception {
        var service = new LdapDirectoryPullService();
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("AD");
        var context = mock(InitialLdapContext.class);

        // Non-numeric USN watermark is ignored.
        var nonNumeric = new BasicAttributes(true);
        nonNumeric.put("highestCommittedUSN", "abc");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(nonNumeric);
        Object dropped =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://ldap.example.test", "incrementalMode", "USN"),
                        true);
        assertNull(ReflectionTestUtils.invokeMethod(dropped, "watermark"));

        // AD without invocationId on dsServiceName yields no watermark at all.
        var withService = new BasicAttributes(true);
        withService.put("highestCommittedUSN", "1000");
        withService.put("dsServiceName", "cn=ntds,dc=example");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(withService);
        when(context.getAttributes(eq("cn=ntds,dc=example"), any(String[].class)))
                .thenReturn(new BasicAttributes(true));
        Object noInvocation =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://ldap.example.test", "incrementalMode", "AUTO"),
                        true);
        assertNull(ReflectionTestUtils.invokeMethod(noInvocation, "watermark"));
        assertEquals(false, ReflectionTestUtils.invokeMethod(noInvocation, "incremental"));

        // String invocationId is appended verbatim; byte[] invocationId is base64 encoded.
        var stringInvocation = new BasicAttributes(true);
        stringInvocation.put("invocationId", "inv-string");
        when(context.getAttributes(eq("cn=ntds,dc=example"), any(String[].class)))
                .thenReturn(stringInvocation);
        Object stringServer =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://ldap.example.test", "incrementalMode", "AUTO"),
                        true);
        assertEquals(
                "ldaps://ldap.example.test:inv-string",
                ReflectionTestUtils.invokeMethod(stringServer, "server"));
        assertEquals("1000", ReflectionTestUtils.invokeMethod(stringServer, "watermark"));

        var bytesInvocation = new BasicAttributes(true);
        bytesInvocation.put("invocationId", new byte[] {1, 2});
        when(context.getAttributes(eq("cn=ntds,dc=example"), any(String[].class)))
                .thenReturn(bytesInvocation);
        Object bytesServer =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://ldap.example.test", "incrementalMode", "AUTO"),
                        true);
        assertEquals(
                "ldaps://ldap.example.test:AQI=",
                ReflectionTestUtils.invokeMethod(bytesServer, "server"));
    }

    @Test
    void windowIncrementalUsnAndTimestampFilters() throws Exception {
        var server = "ldaps://dc.example:" + Base64.getEncoder().encodeToString(new byte[16]);
        var cursorState =
                state(
                        2L,
                        JSON.toJSONString(
                                Map.of(
                                        "kind", "USN",
                                        "watermark", "900",
                                        "server", server)),
                        new Date());
        var cursors = mock(DirectoryCursorDao.class);
        when(cursors.find(1L)).thenReturn(cursorState);
        var configs = mock(DirectoryConfigurationService.class);
        var row = new DirectoryConfigurationDO();
        row.setVersion(2L);
        when(configs.required(1L)).thenReturn(row);
        var service = service(cursors, configs);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("AD");
        var context = mock(InitialLdapContext.class);
        var root = new BasicAttributes(true);
        root.put("highestCommittedUSN", "1000");
        root.put("dsServiceName", "cn=ntds,dc=example");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
        var dsa = new BasicAttributes(true);
        dsa.put("invocationId", new byte[16]);
        when(context.getAttributes(eq("cn=ntds,dc=example"), any(String[].class)))
                .thenReturn(dsa);
        Object result =
                ReflectionTestUtils.invokeMethod(
                        service,
                        "window",
                        context,
                        source,
                        Map.of("url", "ldaps://dc.example", "incrementalMode", "AUTO"),
                        true);
        assertEquals(true, ReflectionTestUtils.invokeMethod(result, "incremental"));
        assertEquals(
                "(&(objectClass=user)(uSNChanged>=900)(uSNChanged<=1000))",
                ReflectionTestUtils.invokeMethod(result, "filter", "(objectClass=user)"));

        // Timestamp mode uses modifyTimestamp and keeps the default reconcile window.
        var tsCursors = mock(DirectoryCursorDao.class);
        when(tsCursors.find(1L))
                .thenReturn(
                        state(
                                1L,
                                JSON.toJSONString(
                                        Map.of(
                                                "kind", "TIMESTAMP",
                                                "watermark", "20240101000000Z",
                                                "server", "ldaps://ldap.example.test")),
                                new Date()));
        var tsConfigs = mock(DirectoryConfigurationService.class);
        var tsRow = new DirectoryConfigurationDO();
        tsRow.setVersion(1L);
        when(tsConfigs.required(1L)).thenReturn(tsRow);
        var tsService = service(tsCursors, tsConfigs);
        var tsContext = mock(InitialLdapContext.class);
        var tsRoot = new BasicAttributes(true);
        tsRoot.put("currentTime", "20240101000001Z");
        when(tsContext.getAttributes(eq(""), any(String[].class))).thenReturn(tsRoot);
        var tsSource = new DirectorySourceDO();
        tsSource.setId(1L);
        tsSource.setSourceType("LDAP");
        Object ts =
                ReflectionTestUtils.invokeMethod(
                        tsService,
                        "window",
                        tsContext,
                        tsSource,
                        Map.of(
                                "url",
                                "ldaps://ldap.example.test",
                                "incrementalMode",
                                "TIMESTAMP"),
                        false);
        assertEquals(true, ReflectionTestUtils.invokeMethod(ts, "incremental"));
        assertEquals(
                "(&(objectClass=person)(modifyTimestamp>=20240101000000Z)(modifyTimestamp<=20240101000001Z))",
                ReflectionTestUtils.invokeMethod(ts, "filter", "(objectClass=person)"));
    }

    @Test
    void windowRejectsPriorWatermarksThatAreAheadOrMalformed() throws Exception {
        for (String[] scenario :
                new String[][] {
                    {"USN", "2000", "1000", "1000"},
                    {"TIMESTAMP", "20240101000002Z", "20240101000001Z", "20240101000001Z"},
                    {"USN", "bad", "1000", "1000"}
                }) {
            boolean usn = scenario[0].equals("USN");
            var server = "ldaps://ldap.example.test";
            var cursors = mock(DirectoryCursorDao.class);
            when(cursors.find(1L))
                    .thenReturn(
                            state(
                                    1L,
                                    JSON.toJSONString(
                                            Map.of(
                                                    "kind", scenario[0],
                                                    "watermark", scenario[1],
                                                    "server", server)),
                                    new Date()));
            var configs = mock(DirectoryConfigurationService.class);
            var row = new DirectoryConfigurationDO();
            row.setVersion(1L);
            when(configs.required(1L)).thenReturn(row);
            var service = service(cursors, configs);
            var source = new DirectorySourceDO();
            source.setId(1L);
            source.setSourceType(usn ? "AD" : "LDAP");
            var context = mock(InitialLdapContext.class);
            var root = new BasicAttributes(true);
            if (usn) root.put("highestCommittedUSN", scenario[2]);
            else root.put("currentTime", scenario[2]);
            when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
            Object result =
                    ReflectionTestUtils.invokeMethod(
                            service,
                            "window",
                            context,
                            source,
                            Map.of("url", server, "incrementalMode", scenario[0]),
                            usn);
            assertEquals(false, ReflectionTestUtils.invokeMethod(result, "incremental"), scenario[1]);
        }
    }

    @Test
    void windowSkipsCursorWhenVersionDiffersOrServicesAreAbsent() throws Exception {
        var server = "ldaps://ldap.example.test";
        String cursor =
                JSON.toJSONString(
                        Map.of(
                                "kind", "TIMESTAMP",
                                "watermark", "20240101000000Z",
                                "server", server));

        var staleCursors = mock(DirectoryCursorDao.class);
        when(staleCursors.find(1L)).thenReturn(state(1L, cursor, new Date()));
        var configs = mock(DirectoryConfigurationService.class);
        var row = new DirectoryConfigurationDO();
        row.setVersion(2L);
        when(configs.required(1L)).thenReturn(row);
        var staleService = service(staleCursors, configs);
        var context = mock(InitialLdapContext.class);
        var root = new BasicAttributes(true);
        root.put("currentTime", "20240101000002Z");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("LDAP");
        Object stale =
                ReflectionTestUtils.invokeMethod(
                        staleService,
                        "window",
                        context,
                        source,
                        Map.of("url", server, "incrementalMode", "AUTO"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(stale, "incremental"));

        // Missing configurations service never consults the cursor row.
        var noConfigCursor = mock(DirectoryCursorDao.class);
        when(noConfigCursor.find(1L)).thenReturn(state(2L, cursor, new Date()));
        var noConfig = service(noConfigCursor, null);
        Object skipped =
                ReflectionTestUtils.invokeMethod(
                        noConfig,
                        "window",
                        context,
                        source,
                        Map.of("url", server, "incrementalMode", "AUTO"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(skipped, "incremental"));
        verify(noConfigCursor).find(1L);

        // Missing cursor service produces a full window.
        var noCursor = service(null, configs);
        Object absent =
                ReflectionTestUtils.invokeMethod(
                        noCursor,
                        "window",
                        context,
                        source,
                        Map.of("url", server, "incrementalMode", "AUTO"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(absent, "incremental"));
    }

    @Test
    void windowValidatesReconcileHoursAndRequiresModeServerKindAndDateMatch() throws Exception {
        var server = "ldaps://ldap.example.test";
        var root = new BasicAttributes(true);
        root.put("currentTime", "20240101000002Z");
        var context = mock(InitialLdapContext.class);
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("LDAP");

        for (Object invalidHours : new Object[] {0, 721}) {
            var cursors = mock(DirectoryCursorDao.class);
            when(cursors.find(1L))
                    .thenReturn(
                            state(
                                    1L,
                                    JSON.toJSONString(
                                            Map.of(
                                                    "kind", "TIMESTAMP",
                                                    "watermark", "20240101000000Z",
                                                    "server", server)),
                                    new Date()));
            var configs = mock(DirectoryConfigurationService.class);
            var row = new DirectoryConfigurationDO();
            row.setVersion(1L);
            when(configs.required(1L)).thenReturn(row);
            var service = service(cursors, configs);
            assertThrows(
                    RuntimeException.class,
                    () ->
                            ReflectionTestUtils.invokeMethod(
                                    service,
                                    "window",
                                    context,
                                    source,
                                    Map.of(
                                            "url",
                                            server,
                                            "incrementalMode",
                                            "AUTO",
                                            "fullReconcileHours",
                                            invalidHours),
                                    false),
                    "hours " + invalidHours);
        }

        // Non-numeric fullReconcileHours defaults to 24 hours.
        var defaultCursors = mock(DirectoryCursorDao.class);
        when(defaultCursors.find(1L))
                .thenReturn(
                        state(
                                1L,
                                JSON.toJSONString(
                                        Map.of(
                                                "kind", "TIMESTAMP",
                                                "watermark", "20240101000000Z",
                                                "server", server)),
                                new Date(System.currentTimeMillis() - 23L * 3600000L)));
        var configs = mock(DirectoryConfigurationService.class);
        var row = new DirectoryConfigurationDO();
        row.setVersion(1L);
        when(configs.required(1L)).thenReturn(row);
        var defaultService = service(defaultCursors, configs);
        Object fresh =
                ReflectionTestUtils.invokeMethod(
                        defaultService,
                        "window",
                        context,
                        source,
                        Map.of(
                                "url",
                                server,
                                "incrementalMode",
                                "AUTO",
                                "fullReconcileHours",
                                "not-a-number"),
                        false);
        assertEquals(true, ReflectionTestUtils.invokeMethod(fresh, "incremental"));

        // Stale last_full_at forces a full sync.
        when(defaultCursors.find(1L))
                .thenReturn(
                        state(
                                1L,
                                JSON.toJSONString(
                                        Map.of(
                                                "kind", "TIMESTAMP",
                                                "watermark", "20240101000000Z",
                                                "server", server)),
                                new Date(System.currentTimeMillis() - 25L * 3600000L)));
        Object stale =
                ReflectionTestUtils.invokeMethod(
                        defaultService,
                        "window",
                        context,
                        source,
                        Map.of("url", server, "incrementalMode", "AUTO"),
                        false);
        assertEquals(false, ReflectionTestUtils.invokeMethod(stale, "incremental"));

        // Requested mode not matching kind, server mismatch, kind mismatch, non-Date timestamp.
        for (int scenario = 0; scenario < 5; scenario++) {
            var cursors = mock(DirectoryCursorDao.class);
            Map<String, Object> saved = new HashMap<>();
            saved.put("kind", scenario == 2 ? "USN" : "TIMESTAMP");
            saved.put("watermark", "20240101000000Z");
            saved.put("server", scenario == 1 ? "ldaps://other" : server);
            Object lastFull = scenario == 3 ? "yesterday" : new Date();
            when(cursors.find(1L))
                    .thenReturn(state(1L, JSON.toJSONString(saved), lastFull));
            var configs2 = mock(DirectoryConfigurationService.class);
            var row2 = new DirectoryConfigurationDO();
            row2.setVersion(1L);
            when(configs2.required(1L)).thenReturn(row2);
            var service2 = service(cursors, configs2);
            String mode =
                    scenario == 0 ? "TIMESTAMP" : scenario == 4 ? "FULL" : "AUTO";
            // scenario 0: requested "TIMESTAMP" is evaluated as kind TIMESTAMP; use USN root to
            // produce a kind mismatch instead.
            var scenarioContext = mock(InitialLdapContext.class);
            var scenarioRoot = new BasicAttributes(true);
            if (scenario == 0) scenarioRoot.put("highestCommittedUSN", "20240101000002Z");
            else scenarioRoot.put("currentTime", "20240101000002Z");
            when(scenarioContext.getAttributes(eq(""), any(String[].class)))
                    .thenReturn(scenarioRoot);
            Object window =
                    ReflectionTestUtils.invokeMethod(
                            service2,
                            "window",
                            scenarioContext,
                            source,
                            Map.of("url", server, "incrementalMode", mode),
                            scenario == 0);
            assertEquals(false, ReflectionTestUtils.invokeMethod(window, "incremental"), "scenario " + scenario);
        }
    }

    @Test
    void mergeKeepsActivePreviousRowsAndOverridesWithChanges() throws Exception {
        var previous = new ArrayList<DirectoryObjectDO>();
        previous.add(object("USER", "u1", 1, "{\"entryUUID\":\"u1\",\"userName\":\"old\"}"));
        previous.add(object("USER", "u2", 1, "{\"entryUUID\":\"u2\",\"userName\":\"kept\"}"));
        previous.add(object("USER", "removed", 0, "{\"entryUUID\":\"removed\"}"));
        previous.add(object("GROUP", "g1", 1, "{\"entryUUID\":\"g1\"}"));
        var update = new HashMap<String, Object>();
        update.put("entryUUID", "u1");
        update.put("userName", "new");
        var service = new LdapDirectoryPullService();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> merged =
                ReflectionTestUtils.invokeMethod(
                        service, "merge", previous, "USER", List.of(update), "entryUUID");
        assertEquals(2, merged.size());
        assertEquals("new", merged.get(0).get("userName"));
        assertEquals("kept", merged.get(1).get("userName"));
    }

    @Test
    void nearestOrgAndCanonicalNormalizeDns() throws Exception {
        var service = new LdapDirectoryPullService();
        String canonical =
                ReflectionTestUtils.invokeMethod(
                        service, "canonical", "CN=Alice,OU=People,DC=Example,DC=Com");
        assertEquals(
                "cn=alice,ou=people,dc=example,dc=com",
                ReflectionTestUtils.invokeMethod(
                        service, "canonical", "cn=alice,ou=people,dc=example,dc=com"));
        assertTrue(canonical.toString().startsWith("cn=alice"));
        Map<String, String> orgByDn =
                Map.of(
                        "ou=people,dc=example,dc=com",
                        "org-people",
                        "dc=example,dc=com",
                        "org-root");
        assertEquals(
                "org-people",
                ReflectionTestUtils.invokeMethod(
                        service,
                        "nearestOrg",
                        "cn=alice,ou=people,dc=example,dc=com",
                        orgByDn));
        assertNull(
                ReflectionTestUtils.invokeMethod(
                        service, "nearestOrg", "cn=alice,dc=other", Map.of()));
    }

    @Test
    void searchRejectsOversizedOrMalformedFilterBeforeQueryingContext() throws Exception {
        var service = new LdapDirectoryPullService();
        var context = mock(InitialLdapContext.class);
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service, "search", context, "dc=example", "no-parens"));
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service,
                                "search",
                                context,
                                "dc=example",
                                "(" + "a".repeat(4096)));
        verify(context, never()).search(anyString(), anyString(), any(SearchControls.class));
    }

    @Test
    void searchConsumesCachedEndPageAndRejectsRepeatedCachedCookie() throws Exception {
        var service = new LdapDirectoryPullService();
        var context = mock(InitialLdapContext.class);
        var pages = mock(DirectoryPageStore.class);
        ReflectionTestUtils.setField(service, "pages", pages);
        when(pages.cached(anyString()))
                .thenReturn(
                        "{\"rows\":[{\"entryUUID\":\"cached\",\"dn\":\"uid=cached,dc=example\"}],\"next\":\"END\"}");
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows =
                    ReflectionTestUtils.invokeMethod(
                            service, "search", context, "dc=example", "(objectClass=person)");
            assertEquals(1, rows.size());
            assertEquals("cached", rows.get(0).get("entryUUID"));
            verify(context, never())
                    .search(anyString(), anyString(), any(SearchControls.class));
        } finally {
            clearResumed();
        }

        var loopPages = mock(DirectoryPageStore.class);
        ReflectionTestUtils.setField(service, "pages", loopPages);
        when(loopPages.cached(anyString())).thenReturn("{\"rows\":[],\"next\":\"AQ==\"}");
        try {
            assertThrows(
                    RuntimeException.class,
                    () ->
                            ReflectionTestUtils.invokeMethod(
                                    service, "search", context, "dc=example", "(objectClass=person)"));
            verify(context, never())
                    .search(anyString(), anyString(), any(SearchControls.class));
        } finally {
            clearResumed();
        }
    }

    @Test
    void searchRejectsAbsentOrNonPagedResponseControls() throws Exception {
        var service = new LdapDirectoryPullService();
        var context = mock(InitialLdapContext.class);
        when(context.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result("uid=a", "a"))));
        when(context.getResponseControls()).thenReturn(null);
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service, "search", context, "dc=example", "(objectClass=person)"));

        var other = mock(InitialLdapContext.class);
        when(other.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result("uid=a", "a"))));
        when(other.getResponseControls())
                .thenReturn(new Control[] {new BasicControl("1.2.3")});
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service, "search", other, "dc=example", "(objectClass=person)"));
    }

    @Test
    void searchPagesUntilEmptyCookieAndRejectsRepeatedServerCookie() throws Exception {
        byte[] nonEmpty = {0x30, 0x07, 0x02, 0x01, 0x00, 0x04, 0x02, 0x01, 0x02};
        byte[] empty = {0x30, 0x05, 0x02, 0x01, 0x00, 0x04, 0x00};
        var service = new LdapDirectoryPullService();
        var pages = mock(DirectoryPageStore.class);
        ReflectionTestUtils.setField(service, "pages", pages);
        var context = mock(InitialLdapContext.class);
        when(context.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(
                        enumeration(List.of(result("uid=a", "a"))),
                        enumeration(List.of(result("uid=b", "b"))));
        when(context.getResponseControls())
                .thenReturn(
                        new Control[] {
                            new PagedResultsResponseControl("1.2.840.113556.1.4.319", false, nonEmpty)
                        },
                        new Control[] {
                            new PagedResultsResponseControl("1.2.840.113556.1.4.319", false, empty)
                        });
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows =
                ReflectionTestUtils.invokeMethod(
                        service, "search", context, "dc=example", "(objectClass=person)");
        assertEquals(List.of("a", "b"), rows.stream().map(r -> r.get("entryUUID")).toList());
        verify(context, times(2))
                .search(anyString(), anyString(), any(SearchControls.class));
        verify(pages, times(2)).save(anyString(), anyString());

        var looping = mock(InitialLdapContext.class);
        when(looping.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result("uid=a", "a"))));
        when(looping.getResponseControls())
                .thenReturn(
                        new Control[] {
                            new PagedResultsResponseControl("1.2.840.113556.1.4.319", false, nonEmpty)
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        ReflectionTestUtils.invokeMethod(
                                service, "search", looping, "dc=example", "(objectClass=person)"));
        verify(looping, times(2))
                .search(anyString(), anyString(), any(SearchControls.class));
    }

    @Test
    void readRowMapsNamesValuesGuidsAndSkipsSensitiveAttributes() throws Exception {
        var attributes = new BasicAttributes(true);
        attributes.put("entryUUID", "uuid-1");
        attributes.put("displayname", "Alice");
        attributes.put("useraccountcontrol", "514");
        attributes.put("pwdaccountlockedtime", "20240101000000Z");
        attributes.put("telephonenumber", "123");
        attributes.put("department", "Engineering");
        attributes.put("userPassword", "secret");
        var guid = new BasicAttribute("objectGUID");
        guid.add(
                java.util.HexFormat.of()
                        .parseHex("33221100554477668899aabbccddeeff"));
        attributes.put(guid);
        var aliases = new BasicAttribute("aliases");
        aliases.add("a");
        aliases.add("b");
        attributes.put(aliases);
        var thumbnail = new BasicAttribute("thumbnailPhoto");
        thumbnail.add(new byte[] {1, 2});
        attributes.put(thumbnail);
        var result = new SearchResult("uid=alice", null, attributes);
        result.setNameInNamespace("uid=alice,ou=People,dc=example");

        Map<String, Object> row = new LdapDirectoryPullService().readRow(null, result);
        assertEquals("uid=alice,ou=People,dc=example", row.get("dn"));
        assertEquals("uuid-1", row.get("entryUUID"));
        assertEquals("Alice", row.get("displayName"));
        assertEquals("514", row.get("userAccountControl"));
        assertEquals("20240101000000Z", row.get("pwdAccountLockedTime"));
        assertEquals("123", row.get("telephoneNumber"));
        assertEquals("Engineering", row.get("department"));
        assertEquals("00112233-4455-6677-8899-aabbccddeeff", row.get("objectGUID"));
        assertEquals(List.of("a", "b"), row.get("aliases"));
        assertEquals("AQI=", row.get("thumbnailPhoto"));
        assertFalse(row.containsKey("userPassword"));
    }

    @Test
    void readRowExpandsRangeAttributesAcrossMultiplePagesAndRejectsMissingContinuation()
            throws Exception {
        String dn = "uid=alice,ou=People,dc=example";
        var columns = new BasicAttributes(true);
        var firstRange = new BasicAttribute("member;range=0-99");
        firstRange.add("a");
        columns.put(firstRange);
        var result = new SearchResult("uid=alice", null, columns);
        result.setNameInNamespace(dn);
        var context = mock(InitialLdapContext.class);
        var pageOne = new BasicAttributes(true);
        var nextRange = new BasicAttribute("member;range=100-199");
        nextRange.add("b");
        pageOne.put(nextRange);
        var pageTwo = new BasicAttributes(true);
        var finalRange = new BasicAttribute("member;range=200-*");
        finalRange.add("c");
        finalRange.add("d");
        pageTwo.put(finalRange);
        when(context.getAttributes(eq(dn), any(String[].class))).thenReturn(pageOne, pageTwo);
        Map<String, Object> row = new LdapDirectoryPullService().readRow(context, result);
        assertEquals(List.of("a", "b", "c", "d"), row.get("member"));

        var missingContext = mock(InitialLdapContext.class);
        when(missingContext.getAttributes(eq(dn), any(String[].class)))
                .thenReturn(new BasicAttributes(true));
        assertThrows(
                RuntimeException.class,
                () -> new LdapDirectoryPullService().readRow(missingContext, result));
    }

    @Test
    void readRowRejectsRangeThatNeverReachesTheFinalSegment() throws Exception {
        String dn = "uid=alice,ou=People,dc=example";
        var columns = new BasicAttributes(true);
        var range = new BasicAttribute("member;range=0-0");
        range.add("seed");
        columns.put(range);
        var result = new SearchResult("uid=alice", null, columns);
        result.setNameInNamespace(dn);
        var context = mock(InitialLdapContext.class);
        when(context.getAttributes(eq(dn), any(String[].class)))
                .thenAnswer(
                        inv -> {
                            String[] requested = inv.getArgument(1);
                            String id = requested[0];
                            int start = id.indexOf("range=") + "range=".length();
                            int n = Integer.parseInt(id.substring(start, id.lastIndexOf('-')));
                            var response = new BasicAttributes(true);
                            response.put("member;range=" + n + "-" + n, "v");
                            return response;
                        });
        assertThrows(
                RuntimeException.class,
                () -> new LdapDirectoryPullService().readRow(context, result));
    }

    private static void clearResumed() {
        @SuppressWarnings("unchecked")
        ThreadLocal<Boolean> resumed =
                (ThreadLocal<Boolean>)
                        ReflectionTestUtils.getField(LdapDirectoryPullService.class, "RESUMED");
        resumed.remove();
    }

    private static LdapDirectoryPullService service(
            DirectoryCursorDao cursors, DirectoryConfigurationService configurations) {
        var service = new LdapDirectoryPullService();
        if (cursors != null) ReflectionTestUtils.setField(service, "cursors", cursors);
        if (configurations != null)
            ReflectionTestUtils.setField(service, "configurations", configurations);
        return service;
    }

    private static Map<String, Object> state(long version, String cursorJson, Object lastFull) {
        Map<String, Object> state = new HashMap<>();
        state.put("config_version", version);
        state.put("cursor_json", cursorJson);
        state.put("last_full_at", lastFull);
        return state;
    }

    private static DirectoryObjectDO object(
            String type, String id, int active, String attributes) {
        var object = new DirectoryObjectDO();
        object.setObjectType(type);
        object.setExternalId(id);
        object.setActive(active);
        object.setAttributesJson(attributes);
        return object;
    }

    private static SearchResult result(String name, String uuid) throws Exception {
        var attributes = new BasicAttributes(true);
        attributes.put("entryUUID", uuid);
        var result = new SearchResult(name, null, attributes);
        result.setNameInNamespace(name + ",dc=example");
        return result;
    }

    private static NamingEnumeration<SearchResult> enumeration(List<SearchResult> rows) {
        var iterator = rows.iterator();
        return new NamingEnumeration<>() {
            public SearchResult next() {
                return iterator.next();
            }

            public boolean hasMore() {
                return iterator.hasNext();
            }

            public void close() {}

            public boolean hasMoreElements() {
                return hasMore();
            }

            public SearchResult nextElement() {
                return next();
            }
        };
    }
}
