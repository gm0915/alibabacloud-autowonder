package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;

import java.util.List;
import java.util.Map;

class ScimControllerCoverageTest {
    private final ScimService scim = mock(ScimService.class);
    private final ScimController controller = new ScimController(scim);

    @Test
    void serviceProviderConfigurationAuthenticatesAndAdvertisesPatchAndFilter() {
        Map<String, Object> config = controller.configuration(1L, "Bearer token");
        verify(scim).authenticate(1L, "Bearer token");
        assertEquals(
                List.of("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"),
                config.get("schemas"));
        assertEquals(Map.of("supported", true), config.get("patch"));
        assertEquals(Map.of("supported", true, "maxResults", 200), config.get("filter"));
        assertEquals(Map.of("supported", false), config.get("changePassword"));
        assertEquals(Map.of("supported", false), config.get("sort"));
        assertEquals(Map.of("supported", false), config.get("etag"));
        assertTrue(((List<?>) config.get("authenticationSchemes")).size() == 1);
    }

    @Test
    void resourceTypesListsUserAndGroupSchemasWithExtensions() {
        Map<String, Object> types = controller.types(1L, "Bearer token");
        assertEquals(2, types.get("totalResults"));
        assertEquals(1, types.get("startIndex"));
        assertEquals(2, types.get("itemsPerPage"));
        assertEquals(
                List.of("urn:ietf:params:scim:api:messages:2.0:ListResponse"),
                types.get("schemas"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources = (List<Map<String, Object>>) types.get("Resources");
        Map<String, Object> user = resources.get(0);
        assertEquals("User", user.get("id"));
        assertEquals("/Users", user.get("endpoint"));
        assertEquals(ScimService.CORE + "User", user.get("schema"));
        assertEquals(2, ((List<?>) user.get("schemaExtensions")).size());
        assertEquals("Group", resources.get(1).get("id"));
        assertNull(resources.get(1).get("schemaExtensions"));
    }

    @Test
    void resourceTypeReturnsMatchingEntryAndRejectsUnknownId() {
        assertEquals("User", controller.resourceType(1L, "User", "Bearer token").get("id"));
        assertEquals("Group", controller.resourceType(1L, "Group", "Bearer token").get("id"));
        ScimException missing =
                assertThrows(
                        ScimException.class,
                        () -> controller.resourceType(1L, "Missing", "Bearer token"));
        assertEquals(404, missing.status);
        assertEquals("notFound", missing.type);
    }

    @Test
    void schemasListAndIndividualSchemaLookups() {
        Map<String, Object> schemas = controller.schemas(1L, "Bearer token");
        assertEquals(4, schemas.get("totalResults"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> resources =
                (List<Map<String, Object>>) schemas.get("Resources");
        assertEquals(ScimService.CORE + "User", resources.get(0).get("id"));
        assertEquals(ScimService.CORE + "Group", resources.get(1).get("id"));
        assertEquals(ScimService.ENTERPRISE, resources.get(2).get("id"));
        assertEquals(DirectoryLoginSubjectService.EXTENSION, resources.get(3).get("id"));

        Map<String, Object> user = controller.schema(1L, ScimService.CORE + "User", "Bearer token");
        assertEquals("User", user.get("name"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> userAttributes =
                (List<Map<String, Object>>) user.get("attributes");
        assertTrue(userAttributes.stream().anyMatch(a -> "userName".equals(a.get("name"))
                && "server".equals(a.get("uniqueness"))));
        assertTrue(userAttributes.stream().anyMatch(a -> "groups".equals(a.get("name"))
                && "readOnly".equals(a.get("mutability"))));
        assertTrue(userAttributes.stream().anyMatch(a -> "emails".equals(a.get("name"))
                && a.get("subAttributes") instanceof List));

        Map<String, Object> group =
                controller.schema(1L, ScimService.CORE + "Group", "Bearer token");
        assertEquals("Group", group.get("name"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groupAttributes =
                (List<Map<String, Object>>) group.get("attributes");
        assertTrue(groupAttributes.stream().anyMatch(a -> "members".equals(a.get("name"))
                && a.get("subAttributes") instanceof List));

        Map<String, Object> enterprise =
                controller.schema(1L, ScimService.ENTERPRISE, "Bearer token");
        assertEquals("EnterpriseUser", enterprise.get("name"));
        assertTrue(enterprise.get("attributes") instanceof List);

        Map<String, Object> extension =
                controller.schema(1L, DirectoryLoginSubjectService.EXTENSION, "Bearer token");
        assertEquals("DirectoryLoginIdentity", extension.get("name"));

        ScimException missing =
                assertThrows(
                        ScimException.class,
                        () -> controller.schema(1L, "unknown-schema", "Bearer token"));
        assertEquals(404, missing.status);
    }

    @Test
    void listDelegatesFilterAndPagingParameters() {
        Map<String, Object> page = Map.of("totalResults", 0);
        when(scim.list(1L, "Users", "userName eq \"a\"", 2, 50)).thenReturn(page);
        assertSame(page, controller.list(1L, "Users", "Bearer token", "userName eq \"a\"", 2, 50));
        verify(scim).authenticate(1L, "Bearer token");
    }

    @Test
    void getCreateReplacePatchAndDeleteDelegateAndSetStatusCodes() {
        Map<String, Object> resource = Map.of("id", "u1");
        when(scim.get(1L, "Users", "u1")).thenReturn(resource);
        assertSame(resource, controller.get(1L, "Users", "u1", "Bearer token"));

        when(scim.create(eq(1L), eq("Users"), anyMap(), eq("Bearer token"))).thenReturn(resource);
        ResponseEntity<Map<String, Object>> created =
                controller.create(1L, "Users", "Bearer token", Map.of("userName", "a"));
        assertEquals(201, created.getStatusCodeValue());
        assertSame(resource, created.getBody());

        when(scim.replace(eq(1L), eq("Users"), eq("u1"), anyMap(), eq("Bearer token")))
                .thenReturn(resource);
        assertSame(
                resource,
                controller.replace(1L, "Users", "u1", "Bearer token", Map.of("userName", "b")));

        when(scim.patch(eq(1L), eq("Groups"), eq("g1"), anyMap(), eq("Bearer token")))
                .thenReturn(resource);
        assertSame(
                resource,
                controller.patch(1L, "Groups", "g1", "Bearer token", Map.of("Operations", List.of())));

        ResponseEntity<Void> deleted = controller.delete(1L, "Users", "u1", "Bearer token");
        assertEquals(204, deleted.getStatusCodeValue());
        assertNull(deleted.getBody());
        verify(scim).delete(1L, "Users", "u1", "Bearer token");
    }

    @Test
    void scimExceptionHandlerRendersScimErrorMediaTypeAndFields() {
        ResponseEntity<Map<String, Object>> response =
                controller.failure(new ScimException(409, "uniqueness"));
        assertEquals(409, response.getStatusCodeValue());
        assertEquals("application/scim+json", response.getHeaders().getContentType().toString());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(
                List.of("urn:ietf:params:scim:api:messages:2.0:Error"), body.get("schemas"));
        assertEquals("409", body.get("status"));
        assertEquals("uniqueness", body.get("scimType"));
    }

    @Test
    void unexpectedHandlerMapsMalformedRequestsTo400AndOthersTo500() {
        ResponseEntity<Map<String, Object>> malformed =
                controller.unexpected(new HttpMessageNotReadableException("bad body"));
        assertEquals(400, malformed.getStatusCodeValue());
        assertEquals(
                "application/scim+json", malformed.getHeaders().getContentType().toString());
        assertEquals("400", malformed.getBody().get("status"));

        ResponseEntity<Map<String, Object>> failure =
                controller.unexpected(new IllegalStateException("boom"));
        assertEquals(500, failure.getStatusCodeValue());
        assertEquals(
                "application/scim+json", failure.getHeaders().getContentType().toString());
        assertEquals("500", failure.getBody().get("status"));
        assertFalse(failure.getBody().containsKey("scimType"));
    }

    @Test
    void authenticationFailurePropagatesFromEveryEndpoint() {
        doThrow(new ScimException(401, "invalidToken"))
                .when(scim)
                .authenticate(eq(1L), any());
        assertThrows(ScimException.class, () -> controller.configuration(1L, "Bearer bad"));
        assertThrows(ScimException.class, () -> controller.types(1L, "Bearer bad"));
        assertThrows(ScimException.class, () -> controller.schemas(1L, "Bearer bad"));
        assertThrows(
                ScimException.class,
                () -> controller.list(1L, "Users", "Bearer bad", null, 1, 100));
        assertThrows(ScimException.class, () -> controller.get(1L, "Users", "u1", "Bearer bad"));
        assertThrows(
                ScimException.class,
                () -> controller.create(1L, "Users", "Bearer bad", Map.of()));
        assertThrows(
                ScimException.class,
                () -> controller.replace(1L, "Users", "u1", "Bearer bad", Map.of()));
        assertThrows(
                ScimException.class,
                () -> controller.patch(1L, "Users", "u1", "Bearer bad", Map.of()));
        assertThrows(ScimException.class, () -> controller.delete(1L, "Users", "u1", "Bearer bad"));
    }
}
