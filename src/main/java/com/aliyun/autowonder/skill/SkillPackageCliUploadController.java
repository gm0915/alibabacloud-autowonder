package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Staging-only multipart endpoint for the short-lived skill-package CLI credential.
 * Bypassed by the session AuthFilter for the exact POST path; authentication uses the
 * scoped {@code awupload_} token and every request re-checks live SKILL write membership.
 * It only stores content-addressed package bytes and returns a package reference; the
 * active Skill record is still changed through the MCP update tool.
 */
@RestController
@RequestMapping("/api/cli/workspaces/{workspaceId}/skill-packages")
public class SkillPackageCliUploadController {

    private final SkillPackageCliUploadTokenService tokenService;
    private final SkillPackageService skillPackageService;
    private final AuditLogService auditLogService;

    public SkillPackageCliUploadController(SkillPackageCliUploadTokenService tokenService,
                                           SkillPackageService skillPackageService,
                                           AuditLogService auditLogService) {
        this.tokenService = tokenService;
        this.skillPackageService = skillPackageService;
        this.auditLogService = auditLogService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<?>> upload(
            @PathVariable("workspaceId") long workspaceId,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "files", required = false) MultipartFile[] files,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "description", required = false) String description,
            @RequestParam(value = "providers", required = false) List<String> providers,
            @RequestParam(value = "expectedMd5", required = false) String expectedMd5,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        long userId = -1L;
        try {
            userId = authenticate(authorization, workspaceId);
            List<MultipartFile> parts = collectParts(file, files);
            if (parts.isEmpty()) {
                throw new BizException(ErrorCode.PARAM_INVALID);
            }
            List<String> providerList = normalizeProviders(providers);
            List<Map<String, Object>> uploaded = new ArrayList<>();
            for (MultipartFile part : parts) {
                uploaded.add(uploadOne(workspaceId, part, type, name, description, providerList, expectedMd5));
            }
            audit(workspaceId, userId, null);
            Object data = uploaded.size() == 1 ? uploaded.get(0) : uploaded;
            return ResponseEntity.ok(Result.ok(data));
        } catch (BizException ex) {
            audit(workspaceId, userId, ex);
            return ResponseEntity.status(statusFor(ex.getCode())).body(Result.fail(ex));
        } catch (IOException ex) {
            audit(workspaceId, userId, ex);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Result.fail(ErrorCode.PARAM_INVALID));
        }
    }

    private Map<String, Object> uploadOne(long workspaceId, MultipartFile part, String type, String name,
                                          String description, List<String> providers, String expectedMd5)
            throws IOException {
        if (part == null || part.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        SkillPackageService.UploadedPackage uploaded = skillPackageService.uploadMcpPackage(
                part.getOriginalFilename(), part.getBytes(), blankToNull(type), blankToNull(name),
                blankToNull(description), providers.isEmpty() ? null : providers,
                blankToNull(expectedMd5), workspaceId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("packageOssRef", uploaded.packageOssRef());
        result.put("fileName", uploaded.fileName());
        result.put("packageSize", uploaded.size());
        result.put("packageMd5", uploaded.md5());
        result.put("packageSha256", uploaded.sha256());
        result.put("type", uploaded.type());
        result.put("name", uploaded.name());
        result.put("description", uploaded.description());
        return result;
    }

    private long authenticate(String authorization, long workspaceId) {
        String scheme = "Bearer ";
        if (authorization == null || authorization.length() < scheme.length()
                || !authorization.regionMatches(true, 0, scheme, 0, scheme.length())) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return tokenService.authenticate(authorization.substring(scheme.length()).trim(), workspaceId);
    }

    private static List<MultipartFile> collectParts(MultipartFile file, MultipartFile[] files) {
        List<MultipartFile> parts = new ArrayList<>();
        if (files != null) {
            for (MultipartFile part : files) {
                if (part != null) {
                    parts.add(part);
                }
            }
        }
        if (file != null) {
            parts.add(file);
        }
        return parts;
    }

    private static List<String> normalizeProviders(List<String> providers) {
        List<String> result = new ArrayList<>();
        if (providers == null) {
            return result;
        }
        for (String provider : providers) {
            if (provider == null) {
                continue;
            }
            for (String value : provider.split(",")) {
                String trimmed = value.trim();
                if (!trimmed.isEmpty()) {
                    result.add(trimmed);
                }
            }
        }
        return result;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Records credential-derived identifiers only; never the token or package payload. */
    private void audit(long workspaceId, long userId, Throwable failure) {
        if (auditLogService == null || userId <= 0) {
            return;
        }
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(workspaceId);
        record.setActorId(userId);
        record.setActorType("HUMAN");
        record.setModule("SKILL");
        record.setAction("CLI_SKILL_PACKAGE_UPLOAD");
        record.setTargetType("skill_package");
        record.setTriggerType("ACTIVE");
        record.setTriggerSource("CLI");
        record.setEventType("skill.package.upload");
        record.detail("success", failure == null);
        if (failure instanceof BizException biz) {
            record.detail("errorCode", biz.getCode());
        }
        auditLogService.record(record);
    }

    private HttpStatus statusFor(String code) {
        if (ErrorCode.UNAUTHORIZED.getCode().equals(code)) {
            return HttpStatus.UNAUTHORIZED;
        }
        if (ErrorCode.NO_PERMISSION.getCode().equals(code)
                || ErrorCode.WORKSPACE_NOT_MEMBER.getCode().equals(code)) {
            return HttpStatus.FORBIDDEN;
        }
        if (ErrorCode.EMAIL_VERIFICATION_REQUIRED.getCode().equals(code)) {
            return HttpStatus.FORBIDDEN;
        }
        if (ErrorCode.PARAM_INVALID.getCode().equals(code)) {
            return HttpStatus.BAD_REQUEST;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}