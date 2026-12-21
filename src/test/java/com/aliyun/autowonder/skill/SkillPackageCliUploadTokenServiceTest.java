package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.branding.PlatformBrandingDao;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.mcp.McpAccessTokenService;
import com.aliyun.autowonder.mcp.WorkitemCliUploadTokenService;
import com.aliyun.autowonder.skill.dto.SkillPackageUploadTokenVO;
import com.aliyun.autowonder.storage.InMemoryObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillPackageCliUploadTokenServiceTest {

    private static final long USER_ID = 7L;
    private static final long WORKSPACE_ID = 100L;
    private static final long OTHER_WORKSPACE_ID = 200L;
    private static final String SECRET = "test-secret-key-that-is-long-enough-32bytes!";

    @Test
    void mintsShortLivedWorkspaceBoundTokenWithCurlTemplates() {
        WorkitemCliUploadTokenService membership = mock(WorkitemCliUploadTokenService.class);
        SkillPackageCliUploadTokenService service = service(membership);

        SkillPackageUploadTokenVO vo = service.mint(
                McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID);

        assertTrue(vo.getToken().startsWith(SkillPackageCliUploadTokenService.TOKEN_PREFIX));
        assertEquals("Bearer", vo.getTokenType());
        assertEquals(1800, vo.getExpiresInSeconds());
        long expiresAt = Instant.parse(vo.getExpiresAt()).getEpochSecond();
        assertTrue(Math.abs(expiresAt - (Instant.now().getEpochSecond() + 1800)) <= 5);
        assertEquals("https://daily.auto-wonder.example.com/api/cli/workspaces/100/skill-packages",
                vo.getUploadUrl());
        assertEquals("AUTOWONDER_UPLOAD_TOKEN", vo.getTokenEnvName());
        assertEquals(List.of("SKILL", "PLUGIN", "HOOK"), vo.getPackageTypes());
        assertEquals(100L * 1024L * 1024L, vo.getMaxPackageSizeBytes());
        assertFalse(vo.getToken().contains(SECRET));
        verify(membership).requireWriteMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
    }

    @Test
    void curlTemplateKeepsTheTokenOutOfTheCurlProcessArguments() {
        SkillPackageUploadTokenVO vo = service(mock(WorkitemCliUploadTokenService.class)).mint(
                McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID);

        boolean posixCurl = false;
        for (String line : vo.getCommand().split("\n")) {
            if (line.contains("curl")) {
                posixCurl = true;
                assertFalse(line.contains(vo.getToken()), "POSIX curl argv leaked the token: " + line);
                assertTrue(line.contains("--config -"), line);
                assertFalse(line.contains("--insecure") || line.contains(" -k"), line);
            }
        }
        assertTrue(posixCurl);
        assertTrue(vo.getCommand().contains("export AUTOWONDER_UPLOAD_TOKEN=" + "'" + vo.getToken() + "'"));

        boolean windowsCurl = false;
        for (String line : vo.getWindowsCommand().split("\n")) {
            if (line.contains("curl.exe")) {
                windowsCurl = true;
                assertFalse(line.contains(vo.getToken()), "Windows curl argv leaked the token: " + line);
                assertTrue(line.contains("--config -"), line);
            }
        }
        assertTrue(windowsCurl);
    }

    @Test
    void mintRejectsCallersWithoutLiveSkillWriteAccess() {
        WorkitemCliUploadTokenService membership = mock(WorkitemCliUploadTokenService.class);
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(membership).requireWriteMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
        SkillPackageCliUploadTokenService service = service(membership);

        BizException failure = assertThrows(BizException.class, () -> service.mint(
                McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());

        BizException nullType = assertThrows(BizException.class,
                () -> service.mint(null, USER_ID, WORKSPACE_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), nullType.getCode());
    }

    @Test
    void authenticatesValidTokenForTheBoundWorkspace() {
        WorkitemCliUploadTokenService membership = mock(WorkitemCliUploadTokenService.class);
        SkillPackageCliUploadTokenService service = service(membership);
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID)
                .getToken();

        assertEquals(USER_ID, service.authenticate(token, WORKSPACE_ID));
        // Once at mint time, once more on use: the live membership is re-checked per request.
        verify(membership, org.mockito.Mockito.times(2))
                .requireWriteMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
    }

    @Test
    void rejectsMissingExpiredTamperedOrForeignPurposeTokens() {
        WorkitemCliUploadTokenService membership = mock(WorkitemCliUploadTokenService.class);
        SkillPackageCliUploadTokenService service = service(membership);
        JwtService jwt = jwtService();
        String valid = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID)
                .getToken();
        String expired = SkillPackageCliUploadTokenService.TOKEN_PREFIX
                + jwt.signScoped(USER_ID, WORKSPACE_ID, SkillPackageCliUploadTokenService.PURPOSE, 0L, -1);
        String foreignPurpose = SkillPackageCliUploadTokenService.TOKEN_PREFIX
                + jwt.signScoped(USER_ID, WORKSPACE_ID, WorkitemCliUploadTokenService.PURPOSE, 0L, 1800);
        String workitemToken = WorkitemCliUploadTokenService.TOKEN_PREFIX
                + jwt.signUserPurpose(USER_ID, WorkitemCliUploadTokenService.PURPOSE, 1800);
        String tampered = valid.substring(0, valid.length() - 4) + "AAAA";

        for (String token : new String[]{null, "", "awdispatch_x", expired, foreignPurpose, workitemToken, tampered}) {
            BizException failure = assertThrows(BizException.class,
                    () -> service.authenticate(token, WORKSPACE_ID), String.valueOf(token));
            assertEquals(ErrorCode.UNAUTHORIZED.getCode(), failure.getCode(), String.valueOf(token));
        }
    }

    @Test
    void rejectsTokenMintedForAnotherWorkspace() {
        SkillPackageCliUploadTokenService service = service(mock(WorkitemCliUploadTokenService.class));
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID)
                .getToken();

        BizException failure = assertThrows(BizException.class,
                () -> service.authenticate(token, OTHER_WORKSPACE_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
    }

    @Test
    void rechecksLiveMembershipOnEveryUse() {
        WorkitemCliUploadTokenService membership = mock(WorkitemCliUploadTokenService.class);
        SkillPackageCliUploadTokenService service = service(membership);
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID)
                .getToken();
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(membership).requireWriteMembership(anyLong(), anyLong(), any());

        BizException failure = assertThrows(BizException.class,
                () -> service.authenticate(token, WORKSPACE_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
    }

    @Test
    void uploadUrlTrimsATrailingSlashFromTheBaseUrl() {
        SkillPackageUploadTokenVO vo = service(mock(WorkitemCliUploadTokenService.class),
                "https://daily.auto-wonder.example.com/")
                .mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID);

        assertEquals("https://daily.auto-wonder.example.com/api/cli/workspaces/100/skill-packages",
                vo.getUploadUrl());
    }

    private SkillPackageCliUploadTokenService service(WorkitemCliUploadTokenService membership) {
        return service(membership, "https://daily.auto-wonder.example.com");
    }

    private SkillPackageCliUploadTokenService service(WorkitemCliUploadTokenService membership, String baseUrl) {
        PlatformBrandingService branding = new PlatformBrandingService(
                mock(PlatformBrandingDao.class), new InMemoryObjectStorage(), new OssProperties(),
                baseUrl, "0.2.130", "x.x.x", false);
        return new SkillPackageCliUploadTokenService(jwtService(), membership, branding);
    }

    private JwtService jwtService() {
        Environment env = mock(Environment.class);
        when(env.getActiveProfiles()).thenReturn(new String[]{"daily"});
        JwtProperties props = new JwtProperties(env);
        props.setSecret(SECRET);
        props.setAccessTtlSeconds(3600);
        props.setRefreshTtlSeconds(7200);
        return new JwtService(props);
    }
}