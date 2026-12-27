package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.auth.jwt.JwtProperties;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.branding.PlatformBrandingDao;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.mcp.McpAccessTokenService;
import com.aliyun.autowonder.mcp.WorkitemCliDownloadTokenService;
import com.aliyun.autowonder.mcp.WorkitemCliUploadTokenService;
import com.aliyun.autowonder.skill.dto.SkillPackageDownloadTokenVO;
import com.aliyun.autowonder.skill.dto.SkillVO;
import com.aliyun.autowonder.storage.InMemoryObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.time.Instant;
import java.util.ArrayList;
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

class SkillPackageCliDownloadTokenServiceTest {

    private static final long USER_ID = 7L;
    private static final long WORKSPACE_ID = 100L;
    private static final long OTHER_WORKSPACE_ID = 200L;
    private static final long SKILL_ID = 31L;
    private static final String SECRET = "test-secret-key-that-is-long-enough-32bytes!";

    @Test
    void mintsShortLivedWorkspaceAndSkillBoundTokenWithCurlTemplates() {
        WorkitemCliDownloadTokenService membership = mock(WorkitemCliDownloadTokenService.class);
        SkillPackageCliDownloadTokenService service = service(membership);

        SkillPackageDownloadTokenVO vo = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED,
                USER_ID, WORKSPACE_ID, skill(SKILL_ID, "demo.zip"));

        assertTrue(vo.getToken().startsWith(SkillPackageCliDownloadTokenService.TOKEN_PREFIX));
        assertEquals("Bearer", vo.getTokenType());
        assertEquals(1800, vo.getExpiresInSeconds());
        long expiresAt = Instant.parse(vo.getExpiresAt()).getEpochSecond();
        assertTrue(Math.abs(expiresAt - (Instant.now().getEpochSecond() + 1800)) <= 5);
        assertEquals("https://daily.auto-wonder.example.com/api/cli/workspaces/100/skills/31/package",
                vo.getDownloadUrl());
        assertEquals("AUTOWONDER_SKILL_DOWNLOAD_TOKEN", vo.getTokenEnvName());
        assertEquals(100L * 1024L * 1024L, vo.getMaxPackageSizeBytes());
        assertEquals(SKILL_ID, vo.getSkillId());
        assertEquals("demo.zip", vo.getFileName());
        assertFalse(vo.getToken().contains(SECRET));
        verify(membership).requireReadMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
    }

    @Test
    void curlTemplateKeepsTheTokenOutOfTheCurlProcessArguments() {
        SkillPackageDownloadTokenVO vo = service(mock(WorkitemCliDownloadTokenService.class)).mint(
                McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID, skill(SKILL_ID, "demo.tar.gz"));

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
        assertTrue(vo.getCommand().contains("-o "), vo.getCommand());
        // E2E helper joins backslash continuations before asserting -o inside the curl statement.
        List<String> curlStatements = new ArrayList<>();
        StringBuilder statement = new StringBuilder();
        for (String line : vo.getCommand().split("\n")) {
            String stripped = line.stripTrailing();
            if (stripped.endsWith("\\")) {
                statement.append(stripped, 0, stripped.length() - 1).append(' ');
                continue;
            }
            statement.append(stripped);
            if (!statement.toString().isBlank()) {
                curlStatements.add(statement.toString());
            }
            statement.setLength(0);
        }
        assertTrue(curlStatements.stream().anyMatch(s -> s.contains("curl ") && s.contains("-o ")),
                "E2E helper expects -o inside the joined curl statement: " + vo.getCommand());
        assertTrue(vo.getCommand().contains(
                "export AUTOWONDER_SKILL_DOWNLOAD_TOKEN=" + "'" + vo.getToken() + "'"));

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
    void mintRejectsDisallowedCallersMissingPackagesAndWithoutLiveSkillReadAccess() {
        WorkitemCliDownloadTokenService membership = mock(WorkitemCliDownloadTokenService.class);
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(membership).requireReadMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
        SkillPackageCliDownloadTokenService service = service(membership);

        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class,
                () -> service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                        skill(SKILL_ID, "demo.zip"))).getCode());
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), assertThrows(BizException.class,
                () -> service.mint(null, USER_ID, WORKSPACE_ID, skill(SKILL_ID, "demo.zip"))).getCode());

        WorkitemCliDownloadTokenService allowed = mock(WorkitemCliDownloadTokenService.class);
        SkillPackageCliDownloadTokenService other = service(allowed);
        assertEquals(ErrorCode.SKILL_NOT_FOUND.getCode(), assertThrows(BizException.class,
                () -> other.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID, null)).getCode());

        SkillVO noPackage = new SkillVO();
        noPackage.setId(SKILL_ID);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> other.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                        noPackage)).getCode());
    }

    @Test
    void rejectsMissingSkillIdentityBlankPackageAndFallsBackToAGenericOutputName() {
        SkillPackageCliDownloadTokenService service = service(mock(WorkitemCliDownloadTokenService.class));

        SkillVO noId = new SkillVO();
        noId.setPackageOssRef("artifact-bucket/t/100/skills/packages/sha/demo.zip");
        assertEquals(ErrorCode.SKILL_NOT_FOUND.getCode(), assertThrows(BizException.class,
                () -> service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                        noId)).getCode());

        SkillVO blankRef = new SkillVO();
        blankRef.setId(SKILL_ID);
        blankRef.setPackageOssRef(" ");
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), assertThrows(BizException.class,
                () -> service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                        blankRef)).getCode());

        SkillPackageDownloadTokenVO minted = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED,
                USER_ID, WORKSPACE_ID, skill(SKILL_ID, null));
        assertTrue(minted.getCommand().contains("-o '<package.zip>'"), minted.getCommand());
        assertTrue(minted.getWindowsCommand().contains("-o \"<package.zip>\""), minted.getWindowsCommand());
    }

    @Test
    void authenticatesValidTokenForTheBoundWorkspaceAndSkill() {
        WorkitemCliDownloadTokenService membership = mock(WorkitemCliDownloadTokenService.class);
        SkillPackageCliDownloadTokenService service = service(membership);
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                skill(SKILL_ID, "demo.zip")).getToken();

        assertEquals(USER_ID, service.authenticate(token, WORKSPACE_ID, SKILL_ID));
        // Once at mint time, once more on use: the live membership is re-checked per request.
        verify(membership, org.mockito.Mockito.times(2))
                .requireReadMembership(WORKSPACE_ID, USER_ID, WorkspaceDomain.SKILL);
    }

    @Test
    void rejectsMissingExpiredTamperedOrForeignPurposeTokens() {
        SkillPackageCliDownloadTokenService service = service(mock(WorkitemCliDownloadTokenService.class));
        JwtService jwt = jwtService();
        String valid = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                skill(SKILL_ID, "demo.zip")).getToken();
        String expired = SkillPackageCliDownloadTokenService.TOKEN_PREFIX
                + jwt.signScoped(USER_ID, WORKSPACE_ID, SkillPackageCliDownloadTokenService.PURPOSE, SKILL_ID, -1);
        String foreignPurpose = SkillPackageCliDownloadTokenService.TOKEN_PREFIX
                + jwt.signScoped(USER_ID, WORKSPACE_ID, WorkitemCliUploadTokenService.PURPOSE, SKILL_ID, 1800);
        String workitemToken = WorkitemCliUploadTokenService.TOKEN_PREFIX
                + jwt.signUserPurpose(USER_ID, WorkitemCliUploadTokenService.PURPOSE, 1800);
        String tampered = valid.substring(0, valid.length() - 4) + "AAAA";

        for (String token : new String[]{null, "", "awdispatch_x", expired, foreignPurpose, workitemToken, tampered}) {
            BizException failure = assertThrows(BizException.class,
                    () -> service.authenticate(token, WORKSPACE_ID, SKILL_ID), String.valueOf(token));
            assertEquals(ErrorCode.UNAUTHORIZED.getCode(), failure.getCode(), String.valueOf(token));
        }
    }

    @Test
    void rejectsTokenMintedForAnotherWorkspaceOrAnotherSkill() {
        SkillPackageCliDownloadTokenService service = service(mock(WorkitemCliDownloadTokenService.class));
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                skill(SKILL_ID, "demo.zip")).getToken();

        BizException workspace = assertThrows(BizException.class,
                () -> service.authenticate(token, OTHER_WORKSPACE_ID, SKILL_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), workspace.getCode());

        BizException skill = assertThrows(BizException.class,
                () -> service.authenticate(token, WORKSPACE_ID, SKILL_ID + 1));
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), skill.getCode());
    }

    @Test
    void rechecksLiveMembershipOnEveryUse() {
        WorkitemCliDownloadTokenService membership = mock(WorkitemCliDownloadTokenService.class);
        SkillPackageCliDownloadTokenService service = service(membership);
        String token = service.mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                skill(SKILL_ID, "demo.zip")).getToken();
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(membership).requireReadMembership(anyLong(), anyLong(), any());

        BizException failure = assertThrows(BizException.class,
                () -> service.authenticate(token, WORKSPACE_ID, SKILL_ID));
        assertEquals(ErrorCode.NO_PERMISSION.getCode(), failure.getCode());
    }

    @Test
    void downloadUrlTrimsATrailingSlashFromTheBaseUrl() {
        SkillPackageDownloadTokenVO vo = service(mock(WorkitemCliDownloadTokenService.class),
                "https://daily.auto-wonder.example.com/")
                .mint(McpAccessTokenService.CredentialType.LONG_LIVED, USER_ID, WORKSPACE_ID,
                        skill(SKILL_ID, "demo.zip"));

        assertEquals("https://daily.auto-wonder.example.com/api/cli/workspaces/100/skills/31/package",
                vo.getDownloadUrl());
    }

    private static SkillVO skill(long id, String fileName) {
        SkillVO skill = new SkillVO();
        skill.setId(id);
        skill.setSourceType("OSS_ZIP");
        skill.setPackageOssRef("artifact-bucket/t/100/skills/packages/sha/demo.zip");
        skill.setPackageFileName(fileName);
        return skill;
    }

    private SkillPackageCliDownloadTokenService service(WorkitemCliDownloadTokenService membership) {
        return service(membership, "https://daily.auto-wonder.example.com");
    }

    private SkillPackageCliDownloadTokenService service(WorkitemCliDownloadTokenService membership, String baseUrl) {
        PlatformBrandingService branding = new PlatformBrandingService(
                mock(PlatformBrandingDao.class), new InMemoryObjectStorage(), new OssProperties(),
                baseUrl, "0.2.130", "x.x.x", false);
        return new SkillPackageCliDownloadTokenService(jwtService(), membership, branding);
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
