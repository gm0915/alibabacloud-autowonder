package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.*;

import javax.naming.directory.BasicAttributes;
import javax.naming.directory.SearchResult;

class DirectorySensitiveAttributesTest {
    @Test
    void ldapAndAdCredentialAttributesNeverReachRawDirectoryRows() throws Exception {
        var attributes = new BasicAttributes(true);
        attributes.put("entryUUID", "stable-user");
        attributes.put("displayName", "Employee");
        attributes.put("userPassword", "private-hash");
        attributes.put("unicodePwd", new byte[] {1, 2});
        attributes.put("ntPwdHistory", new byte[] {3});
        attributes.put("supplementalCredentials", new byte[] {4});
        attributes.put("dBCSPwd", new byte[] {5});
        attributes.put("msDS-KeyCredentialLink", "private-device-credential");
        var result = new SearchResult("uid=employee", null, attributes);
        result.setNameInNamespace("uid=employee,ou=People,dc=example,dc=test");
        var row = new LdapDirectoryPullService().readRow(null, result);
        assertEquals("stable-user", row.get("entryUUID"));
        assertEquals("Employee", row.get("displayName"));
        for (String secret :
                List.of(
                        "userPassword",
                        "unicodePwd",
                        "ntPwdHistory",
                        "supplementalCredentials",
                        "dBCSPwd",
                        "msDS-KeyCredentialLink")) assertFalse(row.containsKey(secret));
        assertFalse(com.aliyun.autowonder.json.JSON.toJSONString(row).contains("private"));
    }

    @Test
    void nestedVendorSecretsAreRemovedWhilePagingCursorIsPreserved() {
        var input =
                Map.<String, Object>of(
                        "data",
                        Map.of(
                                "items",
                                List.of(
                                        Map.of(
                                                "user_id",
                                                "employee",
                                                "app_secret",
                                                "private-secret",
                                                "custom",
                                                Map.of(
                                                        "access_token",
                                                        "private-token",
                                                        "employeeNumber",
                                                        "42")))),
                        "page_token",
                        "next-page");
        var clean = DirectorySensitiveAttributes.cleanMap(input);
        String json = com.aliyun.autowonder.json.JSON.toJSONString(clean);
        assertFalse(json.contains("private"));
        assertTrue(json.contains("employeeNumber"));
        assertEquals("next-page", clean.get("page_token"));
    }

    @Test
    void mappingAndSchemaRejectCredentialPathsAtTheServerBoundary() {
        var mappings = new DirectoryMappingService();
        assertThrows(
                RuntimeException.class,
                () ->
                        mappings.validate(
                                "LDAP",
                                List.of(
                                        Map.of("target", "externalId", "sourcePath", "entryUUID"),
                                        Map.of(
                                                "target",
                                                "nickname",
                                                "sourcePath",
                                                "userPassword"))));
        var service =
                new DirectorySchemaService(
                        mock(DirectorySchemaDao.class),
                        mock(DirectoryConfigurationService.class),
                        mock(DirectorySourceService.class));
        var source = new DirectorySourceDO();
        source.setSourceType("FEISHU");
        var raw =
                new DirectoryPullResult(
                        List.of(),
                        List.of(),
                        Map.of("employee", Map.of("user_id", "employee", "app_secret", "private")));
        String metadata =
                com.aliyun.autowonder.json.JSON.toJSONString(
                        service.inspect(source, new DirectoryConfigurationDO(), raw));
        assertFalse(metadata.contains("app_secret"));
        assertTrue(metadata.contains("user_id"));
    }
}
