package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.mcp.McpAccessTokenService;
import com.aliyun.autowonder.mcp.WorkitemCliDownloadTokenService;
import com.aliyun.autowonder.skill.dto.SkillPackageDownloadTokenVO;
import com.aliyun.autowonder.skill.dto.SkillVO;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * Mints and verifies the short-lived, workspace- and skill-bound, read-only credential used by the
 * skill-package CLI download endpoint. It reuses the {@code awdownload_} prefix and JWT signing of
 * the workitem CLI download token but carries its own purpose and the skill id as subject, so the
 * two cannot be interchanged. Every verification re-checks live SKILL read membership.
 */
@Service
public class SkillPackageCliDownloadTokenService {

    public static final String TOKEN_PREFIX = "awdownload_";
    public static final String PURPOSE = "skill-package-download";
    public static final String TOKEN_ENV_NAME = "AUTOWONDER_SKILL_DOWNLOAD_TOKEN";
    public static final Duration TOKEN_TTL = Duration.ofMinutes(30);
    public static final long MAX_PACKAGE_SIZE_BYTES = SkillPackageService.MAX_PACKAGE_SIZE;

    private static final String DOWNLOAD_PATH = "/api/cli/workspaces/";
    private static final Set<McpAccessTokenService.CredentialType> USER_CREDENTIALS = Set.of(
            McpAccessTokenService.CredentialType.LONG_LIVED,
            McpAccessTokenService.CredentialType.DISPATCH,
            McpAccessTokenService.CredentialType.CONVERSATION);

    private final JwtService jwtService;
    private final WorkitemCliDownloadTokenService membership;
    private final PlatformBrandingService brandingService;

    public SkillPackageCliDownloadTokenService(JwtService jwtService,
                                               WorkitemCliDownloadTokenService membership,
                                               PlatformBrandingService brandingService) {
        this.jwtService = jwtService;
        this.membership = membership;
        this.brandingService = brandingService;
    }

    /** Mints a 30-minute token bound to user, workspace and skill; rejects a caller without live read access. */
    public SkillPackageDownloadTokenVO mint(McpAccessTokenService.CredentialType credentialType,
                                            long userId, long workspaceId, SkillVO skill) {
        if (credentialType == null || !USER_CREDENTIALS.contains(credentialType)) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        if (skill == null || skill.getId() == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        if (skill.getPackageOssRef() == null || skill.getPackageOssRef().isBlank()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.package_missing", new Object[]{},
                    "该技能无上传包");
        }
        membership.requireReadMembership(workspaceId, userId, WorkspaceDomain.SKILL);
        long ttlSeconds = TOKEN_TTL.getSeconds();
        String token = TOKEN_PREFIX + jwtService.signScoped(userId, workspaceId, PURPOSE, skill.getId(), ttlSeconds);
        String downloadUrl = downloadUrl(workspaceId, skill.getId());
        long now = Instant.now().getEpochSecond();

        SkillPackageDownloadTokenVO vo = new SkillPackageDownloadTokenVO();
        vo.setSkillId(skill.getId());
        vo.setFileName(skill.getPackageFileName());
        vo.setToken(token);
        vo.setTokenType("Bearer");
        vo.setExpiresInSeconds(ttlSeconds);
        vo.setExpiresAt(Instant.ofEpochSecond(now + ttlSeconds).toString());
        vo.setDownloadUrl(downloadUrl);
        vo.setTokenEnvName(TOKEN_ENV_NAME);
        vo.setCommand(posixCommand(token, downloadUrl, skill.getPackageFileName()));
        vo.setWindowsCommand(windowsCommand(token, downloadUrl, skill.getPackageFileName()));
        vo.setMaxPackageSizeBytes(MAX_PACKAGE_SIZE_BYTES);
        return vo;
    }

    /**
     * Verifies a download token presented to the CLI endpoint and returns the bound user id.
     * Wrong purpose, expired or tampered tokens are unauthorized; a token minted for another
     * workspace is forbidden, and a token whose subject is another skill is unauthorized.
     * The token is never echoed in the error.
     */
    public long authenticate(String token, long workspaceId, long skillId) {
        long userId;
        long claimedWorkspace;
        long subjectId;
        try {
            if (token == null || !token.startsWith(TOKEN_PREFIX)) {
                throw new IllegalArgumentException("invalid prefix");
            }
            Map<String, Object> claims = jwtService.parseScoped(token.substring(TOKEN_PREFIX.length()));
            if (!PURPOSE.equals(claims.get("purpose"))) {
                throw new IllegalArgumentException("invalid purpose");
            }
            userId = ((Number) claims.get("uid")).longValue();
            claimedWorkspace = ((Number) claims.get("workspace")).longValue();
            subjectId = ((Number) claims.get("subjectId")).longValue();
        } catch (Exception e) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (claimedWorkspace != workspaceId) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        if (subjectId != skillId) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        membership.requireReadMembership(workspaceId, userId, WorkspaceDomain.SKILL);
        return userId;
    }

    private String downloadUrl(long workspaceId, long skillId) {
        String base = brandingService.effectivePublicBaseUrl();
        if (base != null && base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + DOWNLOAD_PATH + workspaceId + "/skills/" + skillId + "/package";
    }

    /** The token stays in an environment variable; only the variable name reaches curl's argv. */
    private String posixCommand(String token, String downloadUrl, String fileName) {
        String output = fileName == null || fileName.isBlank() ? "<package.zip>" : fileName;
        return "export " + TOKEN_ENV_NAME + "=" + posixQuote(token) + "\n\n"
                + "printf 'header = \"Authorization: Bearer %s\"\\n' \"$" + TOKEN_ENV_NAME + "\" | curl -fsSL --config - \\\n"
                + "  -o " + posixQuote(output) + " \\\n"
                + "  " + posixQuote(downloadUrl);
    }

    private String windowsCommand(String token, String downloadUrl, String fileName) {
        String output = fileName == null || fileName.isBlank() ? "<package.zip>" : fileName;
        return "set " + TOKEN_ENV_NAME + "=" + token + "\n\n"
                + "echo header = \"Authorization: Bearer %" + TOKEN_ENV_NAME + "%\" | "
                + "curl.exe -fsSL --config - -o \"" + output.replace("\"", "") + "\" \"" + downloadUrl + "\"";
    }

    private static String posixQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
