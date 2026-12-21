package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.auth.directory.dto.*;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/platform/directory")
public class DirectoryAdminController {
    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryRoleService roleService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.branding.PlatformBrandingService brandingService;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryAttributeService attributes;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryAuditService audits;
    @org.springframework.beans.factory.annotation.Autowired private DirectorySchemaService schemas;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryEventService events;
    private final SystemAdminService admins;
    private final DirectoryConfigurationService configurations;
    private final DirectoryMappingService mappings;
    private final DirectorySourceService sources;
    private final DirectorySyncService sync;
    private final DirectoryPublishService publisher;

    public DirectoryAdminController(
            SystemAdminService admins,
            DirectoryConfigurationService configurations,
            DirectoryMappingService mappings,
            DirectorySourceService sources,
            DirectorySyncService sync,
            DirectoryPublishService publisher) {
        this.admins = admins;
        this.configurations = configurations;
        this.mappings = mappings;
        this.sources = sources;
        this.sync = sync;
        this.publisher = publisher;
    }

    @PostMapping("/sources")
    public Result<DirectorySourceVO> create(@RequestBody CreateDirectorySourceRequest request) {
        admin();
        return Result.ok(configurations.create(request));
    }

    @GetMapping("/sources/{id}/configuration")
    public Result<Map<String, Object>> configuration(@PathVariable Long id) {
        admin();
        return Result.ok(configurations.current(id));
    }

    @PutMapping("/sources/{id}/configuration")
    public Result<Map<String, Object>> save(
            @PathVariable Long id, @RequestBody DirectoryConfigurationRequest request) {
        admin();
        return Result.ok(configurations.save(id, request));
    }

    @GetMapping("/sources/{id}/mapping-targets")
    public Result<Map<String, Object>> targets(@PathVariable Long id) {
        admin();
        return Result.ok(
                Map.of("items", mappings.targets(sources.findRequired(id).getSourceType())));
    }

    @PostMapping("/sources/{id}/configuration/rollback")
    public Result<Map<String, Object>> rollback(
            @PathVariable Long id, @RequestBody Map<String, Long> request) {
        admin();
        return Result.ok(
                configurations.rollback(
                        id, request.get("version"), request.get("expectedVersion")));
    }

    @PostMapping("/sources/{id}/checks")
    public Result<Map<String, Object>> check(@PathVariable Long id) {
        admin();
        return Result.ok(sync.check(id));
    }

    @PostMapping("/sources/{id}/runs")
    public Result<DirectoryRunDO> run(
            @PathVariable Long id, @RequestBody(required = false) Map<String, Object> request) {
        admin();
        return Result.ok(
                sync.run(
                        id,
                        request != null && Boolean.TRUE.equals(request.get("preview")),
                        AutoWonderContext.get().getUserId()));
    }

    @GetMapping("/sources/{id}/runs")
    public Result<Map<String, Object>> runs(@PathVariable Long id) {
        admin();
        return Result.ok(Map.of("items", sync.runs(id)));
    }

    @PostMapping("/sources/{id}/credentials")
    public Result<Map<String, Object>> token(@PathVariable Long id, HttpServletRequest request) {
        admin();
        String base = brandingService.effectivePublicBaseUrl();
        return Result.ok(configurations.issueToken(id, base));
    }

    @DeleteMapping("/sources/{id}/credentials")
    public Result<Void> revoke(@PathVariable Long id) {
        admin();
        configurations.revokeToken(id);
        return Result.ok(null);
    }

    @PostMapping("/sources/{id}/users/{externalId}/link")
    public Result<Void> link(
            @PathVariable Long id,
            @PathVariable String externalId,
            @RequestBody Map<String, Long> request) {
        admin();
        publisher.link(id, externalId, request.get("userId"));
        return Result.ok(null);
    }

    @GetMapping("/sources/{id}/role-rules")
    public Result<Map<String, Object>> roleRules(@PathVariable Long id) {
        admin();
        sources.findRequired(id);
        return Result.ok(Map.of("items", roleService.list(id)));
    }

    @PutMapping("/sources/{id}/role-rules")
    public Result<Map<String, Object>> saveRoleRules(
            @PathVariable Long id, @RequestBody RoleRulesRequest request) {
        admin();
        return Result.ok(
                Map.of(
                        "items",
                        roleService.save(
                                id, request.items(), AutoWonderContext.get().getUserId())));
    }

    public record RoleRulesRequest(List<DirectoryRoleRuleDO> items) {}

    @GetMapping("/sources/{id}/proposals")
    public Result<Map<String, Object>> proposals(@PathVariable Long id) {
        admin();
        return Result.ok(Map.of("items", sync.proposals(id)));
    }

    @PostMapping("/sources/{id}/proposals/{proposalId}/approve")
    public Result<Map<String, Object>> approve(
            @PathVariable Long id, @PathVariable String proposalId) {
        admin();
        return Result.ok(sync.approve(id, proposalId, AutoWonderContext.get().getUserId()));
    }

    @PostMapping("/sources/{id}/proposals/{proposalId}/reject")
    public Result<Void> reject(@PathVariable Long id, @PathVariable String proposalId) {
        admin();
        publisher.reject(id, proposalId, AutoWonderContext.get().getUserId());
        return Result.ok(null);
    }

    @GetMapping("/sources/{id}/role-targets")
    public Result<Map<String, Object>> roleTargets(@PathVariable Long id) {
        admin();
        sources.findRequired(id);
        return Result.ok(Map.of("items", roleService.targets(AutoWonderContext.get().getUserId())));
    }

    @GetMapping("/sources/{id}/conflicts")
    public Result<Map<String, Object>> conflicts(@PathVariable Long id) {
        admin();
        sources.findRequired(id);
        return Result.ok(Map.of("items", attributes.conflicts(id)));
    }

    @GetMapping("/sources/{id}/audit")
    public Result<Map<String, Object>> audit(@PathVariable Long id) {
        admin();
        sources.findRequired(id);
        return Result.ok(Map.of("items", audits.list(id)));
    }

    @GetMapping("/sources/{id}/schema")
    public Result<Map<String, Object>> schema(@PathVariable Long id) {
        admin();
        return Result.ok(schemas.current(id));
    }

    @PutMapping("/sources/{id}/events/credentials")
    public Result<Map<String, Object>> eventCredentials(
            @PathVariable Long id, @RequestBody EventCredentialRequest request) {
        admin();
        return Result.ok(
                events.credentials(
                        id,
                        request.expectedVersion(),
                        request.token(),
                        request.encryptKey(),
                        Boolean.TRUE.equals(request.clear())));
    }

    public record EventCredentialRequest(
            Long expectedVersion, String token, String encryptKey, Boolean clear) {}

    @GetMapping("/sources/{id}/events")
    public Result<Map<String, Object>> eventList(@PathVariable Long id) {
        admin();
        return Result.ok(Map.of("items", events.list(id)));
    }

    @PostMapping("/sources/{id}/events/{eventId}/retry")
    public Result<Void> retryEvent(
            @PathVariable Long id,
            @PathVariable Long eventId,
            @RequestBody Map<String, Long> request) {
        admin();
        events.retry(id, eventId, request.get("expectedVersion"));
        return Result.ok(null);
    }

    private void admin() {
        admins.requireSystemAdmin(AutoWonderContext.get().getUserId(), "管理企业目录");
    }
}
