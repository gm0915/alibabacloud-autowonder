package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SkillPackageCliUploadControllerTest {

    private static final long USER_ID = 7L;
    private static final long WORKSPACE_ID = 100L;
    private static final long OTHER_WORKSPACE_ID = 200L;
    private static final String TOKEN = "good-token";

    private SkillPackageCliUploadTokenService tokenService;
    private SkillPackageService skillPackageService;
    private AuditLogService auditLogService;
    private MockMvc mvc;
    private String uploadPath;

    @BeforeEach
    void setUp() {
        tokenService = mock(SkillPackageCliUploadTokenService.class);
        skillPackageService = mock(SkillPackageService.class);
        auditLogService = mock(AuditLogService.class);
        doThrow(new BizException(ErrorCode.UNAUTHORIZED)).when(tokenService).authenticate(any(), anyLong());
        doReturn(USER_ID).when(tokenService).authenticate(eq(TOKEN), anyLong());
        when(skillPackageService.uploadMcpPackage(anyString(), any(byte[].class), any(), any(), any(), any(), any(),
                eq(WORKSPACE_ID))).thenAnswer(invocation -> {
            String fileName = invocation.getArgument(0);
            return new SkillPackageService.UploadedPackage(
                    "artifact-bucket/t/100/skills/packages/sha/" + fileName, fileName, 3L, "md5", "sha",
                    "SKILL", "demo", "Demo");
        });
        mvc = MockMvcBuilders.standaloneSetup(
                new SkillPackageCliUploadController(tokenService, skillPackageService, auditLogService)).build();
        uploadPath = "/api/cli/workspaces/" + WORKSPACE_ID + "/skill-packages";
    }

    @Test
    void singleFileUploadReturnsPackageReferenceObject() throws Exception {
        var response = mvc.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .param("type", "SKILL")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.packageOssRef").value("artifact-bucket/t/100/skills/packages/sha/demo.zip"))
                .andExpect(jsonPath("$.data.packageMd5").value("md5"))
                .andExpect(jsonPath("$.data.packageSha256").value("sha"))
                .andReturn();

        assertFalse(response.getResponse().getContentAsString().contains(TOKEN));
        verify(tokenService).authenticate(TOKEN, WORKSPACE_ID);
        verify(auditLogService).record(any(AuditLogRecord.class));
    }

    @Test
    void multipleFilesReturnAListAndForwardProviders() throws Exception {
        var providers = ArgumentCaptor.forClass(List.class);
        mvc.perform(multipart(uploadPath)
                        .file(new MockMultipartFile("files", "one.zip", "application/zip", new byte[]{1}))
                        .file(new MockMultipartFile("files", "two.zip", "application/zip", new byte[]{2}))
                        .param("providers", "claude,qoder")
                        .param("type", "PLUGIN")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].fileName").value("one.zip"))
                .andExpect(jsonPath("$.data[1].fileName").value("two.zip"));

        verify(skillPackageService, org.mockito.Mockito.times(2)).uploadMcpPackage(anyString(),
                any(byte[].class), eq("PLUGIN"), any(), any(), providers.capture(), any(), eq(WORKSPACE_ID));
        assertTrue(providers.getAllValues().get(0).equals(List.of("claude", "qoder")));
    }

    @Test
    void missingOrInvalidCredentialsReturn401() throws Exception {
        for (String authorization : new String[]{null, "Bearer", "Bearer ", "Bearer bad-token"}) {
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request =
                    multipart(uploadPath).file(zip("demo.zip"));
            if (authorization != null) {
                request = request.header("Authorization", authorization);
            }
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
        verify(skillPackageService, never()).uploadMcpPackage(anyString(), any(byte[].class), any(), any(), any(),
                any(), any(), anyLong());
    }

    @Test
    void tokenForAnotherWorkspaceOrRevokedMembershipReturns403() throws Exception {
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(tokenService).authenticate(eq(TOKEN), eq(OTHER_WORKSPACE_ID));
        mvc.perform(multipart("/api/cli/workspaces/" + OTHER_WORKSPACE_ID + "/skill-packages")
                        .file(zip("demo.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isForbidden());

        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(tokenService).authenticate(eq(TOKEN), eq(WORKSPACE_ID));
        mvc.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isForbidden());
    }

    @Test
    void requestWithoutFilesReturns400() throws Exception {
        mvc.perform(multipart(uploadPath).header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_INVALID.getCode()));
    }

    @Test
    void invalidArchiveReturns400WithoutEchoingTheToken() throws Exception {
        when(skillPackageService.uploadMcpPackage(anyString(), any(byte[].class), any(), any(), any(), any(), any(),
                eq(WORKSPACE_ID))).thenThrow(new BizException(ErrorCode.PARAM_INVALID));

        var response = mvc.perform(multipart(uploadPath)
                        .file(zip("broken.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_INVALID.getCode()))
                .andReturn();

        assertFalse(response.getResponse().getContentAsString().contains(TOKEN));
        var audit = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(audit.capture());
        assertFalse((Boolean) audit.getValue().getDetail().get("success"));
    }

    @Test
    void emptyFileReturns400() throws Exception {
        mvc.perform(multipart(uploadPath)
                        .file(new MockMultipartFile("file", "empty.zip", "application/zip", new byte[0]))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_INVALID.getCode()));
    }

    @Test
    void emailVerificationRequiredReturns403() throws Exception {
        doThrow(new BizException(ErrorCode.EMAIL_VERIFICATION_REQUIRED))
                .when(tokenService).authenticate(eq(TOKEN), eq(WORKSPACE_ID));

        mvc.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.EMAIL_VERIFICATION_REQUIRED.getCode()));
    }

    @Test
    void unclassifiedFailureReturns500() throws Exception {
        when(skillPackageService.uploadMcpPackage(anyString(), any(byte[].class), any(), any(), any(), any(), any(),
                eq(WORKSPACE_ID))).thenThrow(new BizException(ErrorCode.SKILL_DUPLICATE_NAME));

        mvc.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(ErrorCode.SKILL_DUPLICATE_NAME.getCode()));
    }

    @Test
    void providersAreTrimmedAndBlankSegmentsDropped() throws Exception {
        var providers = ArgumentCaptor.forClass(List.class);
        mvc.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .param("providers", " claude ,,qoder ")
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk());

        verify(skillPackageService).uploadMcpPackage(anyString(), any(byte[].class), any(), any(), any(),
                providers.capture(), any(), eq(WORKSPACE_ID));
        assertTrue(providers.getValue().equals(List.of("claude", "qoder")));
    }

    @Test
    void fileAndFilesAreCombined() throws Exception {
        mvc.perform(multipart(uploadPath)
                        .file(new MockMultipartFile("files", "batch.zip", "application/zip", new byte[]{1}))
                        .file(zip("single.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].fileName").value("batch.zip"))
                .andExpect(jsonPath("$.data[1].fileName").value("single.zip"));
    }

    @Test
    void succeedsWithoutAnAuditService() throws Exception {
        MockMvc noAudit = MockMvcBuilders.standaloneSetup(
                new SkillPackageCliUploadController(tokenService, skillPackageService, null)).build();

        noAudit.perform(multipart(uploadPath)
                        .file(zip("demo.zip"))
                        .header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk());
    }

    private static MockMultipartFile zip(String name) {
        return new MockMultipartFile("file", name, "application/zip",
                ("PK\u0003\u0004" + name).getBytes(StandardCharsets.ISO_8859_1));
    }
}