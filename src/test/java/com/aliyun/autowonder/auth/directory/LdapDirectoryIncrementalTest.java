package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import javax.naming.NamingEnumeration;
import javax.naming.directory.*;
import javax.naming.ldap.*;

class LdapDirectoryIncrementalTest {
    @Test
    void adWatermarkIsBoundedAndRebuildsAfterDcInvocationChanges() throws Exception {
        var context = mock(InitialLdapContext.class);
        var root = new BasicAttributes(true);
        root.put("highestCommittedUSN", "1000");
        root.put("dsServiceName", "cn=ntds,dc=example");
        when(context.getAttributes(eq(""), any(String[].class))).thenReturn(root);
        var dsa = new BasicAttributes(true);
        dsa.put("invocationId", new byte[16]);
        when(context.getAttributes(eq("cn=ntds,dc=example"), any(String[].class))).thenReturn(dsa);
        var cursor = mock(DirectoryCursorDao.class);
        var configService = mock(DirectoryConfigurationService.class);
        var row = new DirectoryConfigurationDO();
        row.setVersion(2L);
        when(configService.required(1L)).thenReturn(row);
        when(cursor.find(1L))
                .thenReturn(
                        Map.of(
                                "config_version",
                                2L,
                                "last_full_at",
                                new Date(),
                                "cursor_json",
                                com.aliyun.autowonder.json.JSON.toJSONString(
                                        Map.of(
                                                "kind",
                                                "USN",
                                                "watermark",
                                                "900",
                                                "server",
                                                "ldaps://dc.example:"
                                                        + Base64.getEncoder()
                                                                .encodeToString(new byte[16])))));
        var service = new LdapDirectoryPullService();
        ReflectionTestUtils.setField(service, "cursors", cursor);
        ReflectionTestUtils.setField(service, "configurations", configService);
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("AD");
        var config = Map.<String, Object>of("url", "ldaps://dc.example", "incrementalMode", "AUTO");
        Object window =
                ReflectionTestUtils.invokeMethod(service, "window", context, source, config, true);
        assertEquals(true, ReflectionTestUtils.invokeMethod(window, "incremental"));
        assertEquals(
                "(&(objectClass=user)(uSNChanged>=900)(uSNChanged<=1000))",
                ReflectionTestUtils.invokeMethod(window, "filter", "(objectClass=user)"));
        byte[] changed = new byte[16];
        changed[0] = 1;
        dsa.put("invocationId", changed);
        Object rebuilt =
                ReflectionTestUtils.invokeMethod(service, "window", context, source, config, true);
        assertEquals(false, ReflectionTestUtils.invokeMethod(rebuilt, "incremental"));
    }

    @Test
    void pagedResumeConsumesStagedPageBeforeRequestingItsNextCookie() throws Exception {
        var context = mock(InitialLdapContext.class);
        var pages = mock(DirectoryPageStore.class);
        when(pages.cached(anyString()))
                .thenReturn(
                        "{\"rows\":[{\"entryUUID\":\"cached\",\"dn\":\"uid=cached,dc=example\"}],\"next\":\"AQ==\"}",
                        null);
        var attributes = new BasicAttributes(true);
        attributes.put("entryUUID", "fresh");
        var result = new SearchResult("uid=fresh", null, attributes);
        result.setNameInNamespace("uid=fresh,dc=example");
        when(context.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result)));
        when(context.getResponseControls())
                .thenReturn(
                        new Control[] {
                            new PagedResultsResponseControl(
                                    "1.2.840.113556.1.4.319",
                                    false,
                                    new byte[] {0x30, 0x05, 0x02, 0x01, 0x00, 0x04, 0x00})
                        });
        var service = new LdapDirectoryPullService();
        ReflectionTestUtils.setField(service, "pages", pages);
        try {
            List<Map<String, Object>> rows =
                    ReflectionTestUtils.invokeMethod(
                            service, "search", context, "dc=example", "(objectClass=person)");
            assertEquals(
                    List.of("cached", "fresh"),
                    rows.stream().map(r -> r.get("entryUUID")).toList());
            verify(context, times(1)).search(anyString(), anyString(), any(SearchControls.class));
            verify(pages).save(anyString(), contains("fresh"));
        } finally {
            ((ThreadLocal<?>)
                            ReflectionTestUtils.getField(LdapDirectoryPullService.class, "RESUMED"))
                    .remove();
        }
    }

    private NamingEnumeration<SearchResult> enumeration(List<SearchResult> rows) {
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
