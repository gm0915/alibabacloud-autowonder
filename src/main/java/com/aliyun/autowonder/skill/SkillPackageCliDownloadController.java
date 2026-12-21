package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.skill.dto.SkillVO;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * Read-only endpoint for the short-lived skill-package CLI credential. Bypassed by the session
 * AuthFilter for the exact GET path; authentication uses the scoped {@code awdownload_} token and
 * every request re-checks live SKILL read membership and the skill's workspace. The package is
 * fetched exactly once and streamed back in its original zip / tar.gz format.
 */
@RestController
@RequestMapping("/api/cli/workspaces/{workspaceId}/skills")
public class SkillPackageCliDownloadController {

    private static final MediaType APPLICATION_ZIP = MediaType.parseMediaType("application/zip");
    private static final MediaType APPLICATION_GZIP = MediaType.parseMediaType("application/gzip");

    private final SkillPackageCliDownloadTokenService tokenService;
    private final SkillService skillService;
    private final SkillPackageService skillPackageService;
    private final AuditLogService auditLogService;

    public SkillPackageCliDownloadController(SkillPackageCliDownloadTokenService tokenService,
                                             SkillService skillService,
                                             SkillPackageService skillPackageService,
                                             AuditLogService auditLogService) {
        this.tokenService = tokenService;
        this.skillService = skillService;
        this.skillPackageService = skillPackageService;
        this.auditLogService = auditLogService;
    }

    @GetMapping("/{id}/package")
    public ResponseEntity<byte[]> download(
            @PathVariable("workspaceId") long workspaceId,
            @PathVariable("id") long id,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        long userId = -1L;
        try {
            userId = authenticate(authorization, workspaceId, id);
            SkillVO skill = skillService.getInTenant(id, workspaceId);
            SkillPackageService.PackageDownload download = skillPackageService.loadPackage(skill);
            ContentDisposition disposition = ContentDisposition.attachment()
                    .filename(download.fileName(), StandardCharsets.UTF_8)
                    .build();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentDisposition(disposition);
            headers.setContentType(APPLICATION_GZIP.equals(contentTypeFor(download.format()))
                    ? APPLICATION_GZIP : APPLICATION_ZIP);
            headers.set("X-Content-Type-Options", "nosniff");
            audit(workspaceId, userId, null);
            return new ResponseEntity<>(download.bytes(), headers, HttpStatus.OK);
        } catch (BizException ex) {
            audit(workspaceId, userId, ex);
            byte[] body = JSON.toJSONString(Result.fail(ex)).getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.status(statusFor(ex.getCode()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(body);
        } catch (RuntimeException ex) {
            audit(workspaceId, userId, ex);
            throw ex;
        }
    }

    private long authenticate(String authorization, long workspaceId, long skillId) {
        String scheme = "Bearer ";
        if (authorization == null || authorization.length() < scheme.length()
                || !authorization.regionMatches(true, 0, scheme, 0, scheme.length())) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return tokenService.authenticate(authorization.substring(scheme.length()).trim(), workspaceId, skillId);
    }

    private static MediaType contentTypeFor(String format) {
        return SkillPackageService.FORMAT_TAR_GZ.equals(format) ? APPLICATION_GZIP : APPLICATION_ZIP;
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
        record.setAction("CLI_SKILL_PACKAGE_DOWNLOAD");
        record.setTargetType("skill_package");
        record.setTriggerType("ACTIVE");
        record.setTriggerSource("CLI");
        record.setEventType("skill.package.download");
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
                || ErrorCode.WORKSPACE_NOT_MEMBER.getCode().equals(code)
                || ErrorCode.EMAIL_VERIFICATION_REQUIRED.getCode().equals(code)) {
            return HttpStatus.FORBIDDEN;
        }
        if (ErrorCode.SKILL_NOT_FOUND.getCode().equals(code)) {
            return HttpStatus.NOT_FOUND;
        }
        if (ErrorCode.PARAM_INVALID.getCode().equals(code)) {
            return HttpStatus.BAD_REQUEST;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
