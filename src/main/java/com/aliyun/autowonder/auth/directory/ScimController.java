package com.aliyun.autowonder.auth.directory;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping(
        value = {"/api/scim/v2/{sourceId}", "/scim/v2/{sourceId}"},
        produces = "application/scim+json")
public class ScimController {
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(ScimController.class);
    private final ScimService scim;

    public ScimController(ScimService scim) {
        this.scim = scim;
    }

    @GetMapping("/ServiceProviderConfig")
    public Map<String, Object> configuration(
            @PathVariable Long sourceId,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"),
                "patch",
                Map.of("supported", true),
                "bulk",
                Map.of("supported", false, "maxOperations", 0, "maxPayloadSize", 0),
                "filter",
                Map.of("supported", true, "maxResults", 200),
                "changePassword",
                Map.of("supported", false),
                "sort",
                Map.of("supported", false),
                "etag",
                Map.of("supported", false),
                "authenticationSchemes",
                List.of(
                        Map.of(
                                "type",
                                "oauthbearertoken",
                                "name",
                                "OAuth Bearer Token",
                                "description",
                                "Source-scoped bearer credential",
                                "primary",
                                true)));
    }

    @GetMapping("/ResourceTypes")
    public Map<String, Object> types(
            @PathVariable Long sourceId,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        return listing(
                List.of(
                        Map.of(
                                "id",
                                "User",
                                "name",
                                "User",
                                "endpoint",
                                "/Users",
                                "schema",
                                ScimService.CORE + "User",
                                "schemaExtensions",
                                List.of(
                                        Map.of("schema", ScimService.ENTERPRISE, "required", false),
                                        Map.of(
                                                "schema",
                                                DirectoryLoginSubjectService.EXTENSION,
                                                "required",
                                                false))),
                        Map.of(
                                "id",
                                "Group",
                                "name",
                                "Group",
                                "endpoint",
                                "/Groups",
                                "schema",
                                ScimService.CORE + "Group")));
    }

    @GetMapping("/ResourceTypes/{id}")
    public Map<String, Object> resourceType(
            @PathVariable Long sourceId,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token) {
        var response = types(sourceId, token);
        for (Object candidate : (List<?>) response.get("Resources"))
            if (candidate instanceof Map<?, ?> type && id.equals(type.get("id")))
                return (Map<String, Object>) type;
        throw new ScimException(404, "notFound");
    }

    @GetMapping("/Schemas")
    public Map<String, Object> schemas(
            @PathVariable Long sourceId,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        return listing(List.of(schema("User"), schema("Group"), enterprise(), identityExtension()));
    }

    @GetMapping("/Schemas/{id}")
    public Map<String, Object> schema(
            @PathVariable Long sourceId,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        if (id.equals(ScimService.ENTERPRISE)) return enterprise();
        if (id.equals(DirectoryLoginSubjectService.EXTENSION)) return identityExtension();
        if (id.equals(ScimService.CORE + "User")) return schema("User");
        if (id.equals(ScimService.CORE + "Group")) return schema("Group");
        throw new ScimException(404, "notFound");
    }

    @GetMapping("/{resource:Users|Groups}")
    public Map<String, Object> list(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @RequestHeader(value = "Authorization", required = false) String token,
            @RequestParam(required = false) String filter,
            @RequestParam(defaultValue = "1") int startIndex,
            @RequestParam(defaultValue = "100") int count) {
        auth(sourceId, token);
        return scim.list(sourceId, resource, filter, startIndex, count);
    }

    @GetMapping("/{resource:Users|Groups}/{id}")
    public Map<String, Object> get(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        return scim.get(sourceId, resource, id);
    }

    @PostMapping("/{resource:Users|Groups}")
    public ResponseEntity<Map<String, Object>> create(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @RequestHeader(value = "Authorization", required = false) String token,
            @RequestBody Map<String, Object> body) {
        auth(sourceId, token);
        return ResponseEntity.status(201).body(scim.create(sourceId, resource, body, token));
    }

    @PutMapping("/{resource:Users|Groups}/{id}")
    public Map<String, Object> replace(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token,
            @RequestBody Map<String, Object> body) {
        auth(sourceId, token);
        return scim.replace(sourceId, resource, id, body, token);
    }

    @PatchMapping("/{resource:Users|Groups}/{id}")
    public Map<String, Object> patch(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token,
            @RequestBody Map<String, Object> body) {
        auth(sourceId, token);
        return scim.patch(sourceId, resource, id, body, token);
    }

    @DeleteMapping("/{resource:Users|Groups}/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable Long sourceId,
            @PathVariable String resource,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String token) {
        auth(sourceId, token);
        scim.delete(sourceId, resource, id, token);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ScimException.class)
    public ResponseEntity<Map<String, Object>> failure(ScimException exception) {
        return ResponseEntity.status(exception.status)
                .contentType(MediaType.parseMediaType("application/scim+json"))
                .body(
                        Map.of(
                                "schemas",
                                List.of("urn:ietf:params:scim:api:messages:2.0:Error"),
                                "status",
                                Integer.toString(exception.status),
                                "scimType",
                                exception.type));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception exception) {
        int status =
                exception
                                        instanceof
                                        org.springframework.http.converter
                                                .HttpMessageNotReadableException
                                || exception
                                        instanceof
                                        org.springframework.web.method.annotation
                                                .MethodArgumentTypeMismatchException
                        ? 400
                        : 500;
        LOG.warn("SCIM request failed: category={}", exception.getClass().getSimpleName());
        return ResponseEntity.status(status)
                .contentType(MediaType.parseMediaType("application/scim+json"))
                .body(
                        Map.of(
                                "schemas",
                                List.of("urn:ietf:params:scim:api:messages:2.0:Error"),
                                "status",
                                Integer.toString(status)));
    }

    private void auth(Long id, String token) {
        scim.authenticate(id, token);
    }

    private Map<String, Object> listing(List<Map<String, Object>> resources) {
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:api:messages:2.0:ListResponse"),
                "totalResults",
                resources.size(),
                "startIndex",
                1,
                "itemsPerPage",
                resources.size(),
                "Resources",
                resources);
    }

    private Map<String, Object> schema(String type) {
        List<Map<String, Object>> attributes = new ArrayList<>();
        attributes.add(attribute("externalId", "string", false, false, "readWrite"));
        if (type.equals("User")) {
            attributes.add(attribute("userName", "string", false, true, "readWrite"));
            attributes.add(attribute("active", "boolean", false, false, "readWrite"));
            attributes.add(attribute("displayName", "string", false, false, "readWrite"));
            attributes.add(
                    complex(
                            "name",
                            false,
                            List.of(
                                    attribute("formatted", "string", false, false, "readWrite"),
                                    attribute("familyName", "string", false, false, "readWrite"),
                                    attribute("givenName", "string", false, false, "readWrite"))));
            for (String name : List.of("emails", "phoneNumbers"))
                attributes.add(
                        complex(
                                name,
                                true,
                                List.of(
                                        attribute("value", "string", false, false, "readWrite"),
                                        attribute("type", "string", false, false, "readWrite"),
                                        attribute(
                                                "primary", "boolean", false, false, "readWrite"))));
            attributes.add(attribute("groups", "complex", true, false, "readOnly"));
        } else {
            attributes.add(attribute("displayName", "string", false, true, "readWrite"));
            attributes.add(
                    complex(
                            "members",
                            true,
                            List.of(
                                    attribute("value", "string", false, true, "readWrite"),
                                    attribute("display", "string", false, false, "readOnly"),
                                    attribute("$ref", "reference", false, false, "readWrite"))));
        }
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:schemas:core:2.0:Schema"),
                "id",
                ScimService.CORE + type,
                "name",
                type,
                "attributes",
                attributes);
    }

    private Map<String, Object> identityExtension() {
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:schemas:core:2.0:Schema"),
                "id",
                DirectoryLoginSubjectService.EXTENSION,
                "name",
                "DirectoryLoginIdentity",
                "attributes",
                List.of(attribute("stableSubject", "string", false, false, "immutable")));
    }

    private Map<String, Object> enterprise() {
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:schemas:core:2.0:Schema"),
                "id",
                ScimService.ENTERPRISE,
                "name",
                "EnterpriseUser",
                "attributes",
                List.of(
                        attribute("employeeNumber", "string", false, false, "readWrite"),
                        attribute("department", "string", false, false, "readWrite"),
                        complex(
                                "manager",
                                false,
                                List.of(attribute("value", "string", false, false, "readWrite")))));
    }

    private Map<String, Object> attribute(
            String name, String type, boolean multi, boolean required, String mutability) {
        return Map.of(
                "name",
                name,
                "type",
                type,
                "multiValued",
                multi,
                "required",
                required,
                "mutability",
                mutability,
                "returned",
                "default",
                "uniqueness",
                name.equals("userName") ? "server" : "none");
    }

    private Map<String, Object> complex(
            String name, boolean multi, List<Map<String, Object>> children) {
        var result = new LinkedHashMap<>(attribute(name, "complex", multi, false, "readWrite"));
        result.put("subAttributes", children);
        return result;
    }
}
