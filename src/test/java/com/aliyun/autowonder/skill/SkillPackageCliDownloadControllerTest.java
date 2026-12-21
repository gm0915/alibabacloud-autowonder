package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.skill.dto.SkillVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SkillPackageCliDownloadControllerTest {

    private static final long USER_ID = 7L;
    private static final long WORKSPACE_ID = 100L;
    private static final long OTHER_WORKSPACE_ID = 200L;
    private static final long SKILL_ID = 31L;
    private static final String TOKEN = "good-token";

    private SkillPackageCliDownloadTokenService tokenService;
    private SkillService skillService;
    private SkillPackageService skillPackageService;
    private AuditLogService auditLogService;
    private MockMvc mvc;
    private SkillVO skill;
    private String downloadPath;

    @BeforeEach
    void setUp() {
        tokenService = mock(SkillPackageCliDownloadTokenService.class);
        skillService = mock(SkillService.class);
        skillPackageService = mock(SkillPackageService.class);
        auditLogService = mock(AuditLogService.class);
        doThrow(new BizException(ErrorCode.UNAUTHORIZED))
                .when(tokenService).authenticate(any(), anyLong(), anyLong());
        doReturn(USER_ID).when(tokenService).authenticate(eq(TOKEN), anyLong(), anyLong());
        skill = new SkillVO();
        skill.setId(SKILL_ID);
        when(skillService.getInTenant(SKILL_ID, WORKSPACE_ID)).thenReturn(skill);
        when(skillPackageService.loadPackage(skill))
                .thenReturn(new SkillPackageService.PackageDownload("demo.zip", "zip",
                        "package-bytes".getBytes(StandardCharsets.UTF_8)));
        mvc = MockMvcBuilders.standaloneSetup(
                new SkillPackageCliDownloadController(tokenService, skillService, skillPackageService,
                        auditLogService)).build();
        downloadPath = "/api/cli/workspaces/" + WORKSPACE_ID + "/skills/" + SKILL_ID + "/package";
    }

    @Test
    void streamsTheOriginalPackageBytesForAValidToken() throws Exception {
        var request = mvc.perform(get(downloadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/zip"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("demo.zip")))
                .andReturn();

        assertTrue(new String(request.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)
                .equals("package-bytes"));
        assertFalse(request.getResponse().getContentAsString().contains(TOKEN));
        verify(tokenService).authenticate(TOKEN, WORKSPACE_ID, SKILL_ID);
        verify(skillPackageService).loadPackage(skill);
        verify(auditLogService).record(any(AuditLogRecord.class));
    }

    @Test
    void tarGzPackagesUseTheGzipMediaType() throws Exception {
        when(skillPackageService.loadPackage(skill))
                .thenReturn(new SkillPackageService.PackageDownload("demo.tar.gz", "tar.gz", new byte[]{1, 2, 3}));

        mvc.perform(get(downloadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/gzip"));
    }

    @Test
    void missingOrInvalidCredentialsReturn401WithoutEchoingTheToken() throws Exception {
        for (String authorization : new String[]{null, "Bearer", "Bearer ", "Bearer bad-token"}) {
            var request = get(downloadPath);
            if (authorization != null) {
                request = request.header("Authorization", authorization);
            }
            var response = mvc.perform(request).andExpect(status().isUnauthorized()).andReturn();
            assertFalse(response.getResponse().getContentAsString().contains("bad-token"));
        }
        verify(skillPackageService, never()).loadPackage(any());
    }

    @Test
    void tokenForAnotherWorkspaceReturns403() throws Exception {
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(tokenService).authenticate(eq(TOKEN), eq(OTHER_WORKSPACE_ID), eq(SKILL_ID));

        mvc.perform(get("/api/cli/workspaces/" + OTHER_WORKSPACE_ID + "/skills/" + SKILL_ID + "/package")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.NO_PERMISSION.getCode()))
                .andExpect(jsonPath("$.success").value(false));
        verify(skillPackageService, never()).loadPackage(any());
    }

    @Test
    void crossWorkspaceOrRevokedSkillAccessReturns403() throws Exception {
        when(skillService.getInTenant(SKILL_ID, WORKSPACE_ID))
                .thenThrow(new BizException(ErrorCode.NO_PERMISSION));

        mvc.perform(get(downloadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isForbidden());
        verify(skillPackageService, never()).loadPackage(any());
    }

    @Test
    void missingSkillReturns404AndMissingPackageReturns400() throws Exception {
        when(skillService.getInTenant(SKILL_ID, WORKSPACE_ID))
                .thenThrow(new BizException(ErrorCode.SKILL_NOT_FOUND));
        mvc.perform(get(downloadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isNotFound());

        doReturn(skill).when(skillService).getInTenant(SKILL_ID, WORKSPACE_ID);
        when(skillPackageService.loadPackage(skill)).thenThrow(new BizException(ErrorCode.PARAM_INVALID));
        mvc.perform(get(downloadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest());
    }
}
