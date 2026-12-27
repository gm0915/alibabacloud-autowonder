package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.mcp.McpAccessTokenService;
import com.aliyun.autowonder.mcp.WorkitemCliUploadTokenService;
import com.aliyun.autowonder.skill.dto.SkillPackageUploadTokenVO;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mints and verifies the short-lived, workspace-bound, upload-only credential used by the
 * skill-package CLI multipart endpoint. It reuses the same {@code awupload_} prefix and JWT
 * signing as the workitem CLI token but carries its own purpose, so the two cannot be
 * interchanged. Every verification re-checks live SKILL write membership.
 */
@Service
public class SkillPackageCliUploadTokenService {

    public static final String TOKEN_PREFIX = "awupload_";
    public static final String PURPOSE = "skill-package-upload";
    public static final String TOKEN_ENV_NAME = "AUTOWONDER_UPLOAD_TOKEN";
    public static final Duration TOKEN_TTL = Duration.ofMinutes(30);
    public static final long MAX_PACKAGE_SIZE_BYTES = 100L * 1024L * 1024L;
    public static final List<String> PACKAGE_TYPES = List.of("SKILL", "PLUGIN", "HOOK");

    private static final String UPLOAD_PATH = "/api/cli/workspaces/";
    private static final Set<McpAccessTokenService.CredentialType> USER_CREDENTIALS = Set.of(
            McpAccessTokenService.CredentialType.LONG_LIVED,
            McpAccessTokenService.CredentialType.DISPATCH,
            McpAccessTokenService.CredentialType.CONVERSATION);

    private final JwtService jwtService;
    private final WorkitemCliUploadTokenService membership;
    private final PlatformBrandingService brandingService;

    public SkillPackageCliUploadTokenService(JwtService jwtService,
                                             WorkitemCliUploadTokenService membership,
                                             PlatformBrandingService brandingService) {
        this.jwtService = jwtService;
        this.membership = membership;
        this.brandingService = brandingService;
    }

    /** Mints a 30-minute token bound to the user and workspace; rejects a caller without live write access. */
    public SkillPackageUploadTokenVO mint(McpAccessTokenService.CredentialType credentialType,
                                          long userId, long workspaceId) {
        if (credentialType == null || !USER_CREDENTIALS.contains(credentialType)) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        membership.requireWriteMembership(workspaceId, userId, WorkspaceDomain.SKILL);
        long ttlSeconds = TOKEN_TTL.getSeconds();
        String token = TOKEN_PREFIX + jwtService.signScoped(userId, workspaceId, PURPOSE, 0L, ttlSeconds);
        String uploadUrl = uploadUrl(workspaceId);
        long now = Instant.now().getEpochSecond();

        SkillPackageUploadTokenVO vo = new SkillPackageUploadTokenVO();
        vo.setToken(token);
        vo.setTokenType("Bearer");
        vo.setExpiresInSeconds(ttlSeconds);
        vo.setExpiresAt(Instant.ofEpochSecond(now + ttlSeconds).toString());
        vo.setUploadUrl(uploadUrl);
        vo.setTokenEnvName(TOKEN_ENV_NAME);
        vo.setCommand(posixCommand(token, uploadUrl));
        vo.setWindowsCommand(windowsCommand(token, uploadUrl));
        vo.setPackageTypes(PACKAGE_TYPES);
        vo.setMaxPackageSizeBytes(MAX_PACKAGE_SIZE_BYTES);
        return vo;
    }

    /**
     * Verifies an upload token presented to the CLI endpoint and returns the bound user id.
     * Wrong purpose, expired or tampered tokens are unauthorized; a token minted for another
     * workspace is forbidden. The token is never echoed in the error.
     */
    public long authenticate(String token, long workspaceId) {
        long userId;
        long claimedWorkspace;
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
        } catch (Exception e) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (claimedWorkspace != workspaceId) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        membership.requireWriteMembership(workspaceId, userId, WorkspaceDomain.SKILL);
        return userId;
    }

    private String uploadUrl(long workspaceId) {
        String base = brandingService.effectivePublicBaseUrl();
        if (base != null && base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + UPLOAD_PATH + workspaceId + "/skill-packages";
    }

    /** The token stays in an environment variable; only the variable name reaches curl's argv. */
    private String posixCommand(String token, String uploadUrl) {
        return "export " + TOKEN_ENV_NAME + "=" + posixQuote(token) + "\n\n"
                + "printf 'header = \"Authorization: Bearer %s\"\\n' \"$" + TOKEN_ENV_NAME + "\" | curl -fsSL --config - \\\n"
                + "  -F \"file=@<package.zip>\" \\\n"
                + "  " + posixQuote(uploadUrl);
    }

    private String windowsCommand(String token, String uploadUrl) {
        return "set " + TOKEN_ENV_NAME + "=" + token + "\n\n"
                + "echo header = \"Authorization: Bearer %" + TOKEN_ENV_NAME + "%\" | "
                + "curl.exe -fsSL --config - -F \"file=@<package.zip>\" \"" + uploadUrl + "\"";
    }

    private static String posixQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}