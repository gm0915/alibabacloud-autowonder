package com.aliyun.autowonder.access;

import com.aliyun.autowonder.aiusage.AiUsageController;
import com.aliyun.autowonder.artifact.ArtifactController;
import com.aliyun.autowonder.branding.PlatformBrandingController;
import com.aliyun.autowonder.executor.ExecutorController;
import com.aliyun.autowonder.integration.AoneIntegrationController;
import com.aliyun.autowonder.integration.ImChannelPublicController;
import com.aliyun.autowonder.integration.dingtalk.DingTalkBindingController;
import com.aliyun.autowonder.integration.feishu.FeishuCallbackController;
import com.aliyun.autowonder.integration.wecom.WecomCallbackController;
import com.aliyun.autowonder.feature.PlatformFeatureSwitchController;
import com.aliyun.autowonder.im.PlatformImChannelConfigController;
import com.aliyun.autowonder.mcp.McpTokenController;
import com.aliyun.autowonder.setting.SystemSettingController;
import com.aliyun.autowonder.user.PasswordResetController;
import com.aliyun.autowonder.workitem.WorkitemController;
import com.aliyun.autowonder.workspace.WorkspaceController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceAccessAnnotationCoverageTest {

    private static final String BASE_PACKAGE = "com.aliyun.autowonder";
    private static final String DEFAULT_ACTION = defaultAction();

    private static final Set<String> EXEMPT_CONTROLLERS = Set.of(
            "com.aliyun.autowonder.aiusage.DaemonTaskUsageController",
            "com.aliyun.autowonder.artifact.DaemonArtifactController",
            "com.aliyun.autowonder.artifact.WorkitemCliUploadController",
            "com.aliyun.autowonder.artifact.WorkitemCliDownloadController",
            "com.aliyun.autowonder.artifact.ScheduledTaskCliUploadController",
            // Staging-only skill-package upload: authenticates with a scoped awupload_ token and
            // re-checks live SKILL write membership on every request, so it carries no logged-in
            // workspace context for the access ladder.
            "com.aliyun.autowonder.skill.SkillPackageCliUploadController",
            // Read-only skill-package download: authenticates with a scoped awdownload_ token and
            // re-checks live SKILL read membership plus skill/workspace ownership on every request,
            // so it carries no logged-in workspace context for the access ladder.
            "com.aliyun.autowonder.skill.SkillPackageCliDownloadController",
            // 派发级分享声明端点：daemon executor token 鉴权（DaemonUploadAuthenticator），
            // 与产物上传同一信任边界，无工作区上下文
            // 对外只读分享：AuthFilter 按不可猜 awshare_ 令牌形态放行，无工作区上下文，
            // 端点自身只返回已显式暴露的产物
            "com.aliyun.autowonder.artifact.ShareController",
            // SSO 登录握手入口：/api/auth/sso/** 整体位于 AuthFilter 匿名白名单，
            // 与 AuthController 一样发生在工作区上下文建立之前，无访问阶梯可挂。
            "com.aliyun.autowonder.auth.federation.FederationAuthController",
            // 管理员救援入口：/api/auth/** 匿名白名单的一部分，凭平台管理员本地密码验证，
            // 发生在工作区上下文建立之前，且不签发普通会话。
            "com.aliyun.autowonder.auth.federation.PlatformEmergencyRecoveryController",
            "com.aliyun.autowonder.controller.HealthCheckController",
            "com.aliyun.autowonder.controller.HelloWorldController",
            "com.aliyun.autowonder.debuglog.DebugLogUploadController",
            "com.aliyun.autowonder.dispatch.DaemonCheckpointController",
            // Runtime requests use DaemonUploadAuthenticator; external signals use a request-scoped JWT.
            // Neither channel carries a logged-in user's workspace access context.
            "com.aliyun.autowonder.dispatch.DaemonDispatchRequestController",
            "com.aliyun.autowonder.dispatch.DaemonRecoveryClaimController",
            "com.aliyun.autowonder.executor.DaemonExecutorEnvironmentController",
            "com.aliyun.autowonder.integration.dingtalk.HttpCallbackTransport",
            "com.aliyun.autowonder.mcp.McpController",
            "com.aliyun.autowonder.memory.store.DaemonMemoryController",
            "com.aliyun.autowonder.notification.NotificationController",
            // Executor write-back for per-requirement acceptance: authenticates with the executor
            // token through DaemonUploadAuthenticator and carries no logged-in workspace context,
            // same trust boundary as artifact uploads.
            "com.aliyun.autowonder.prd.DaemonPrdAcceptanceController",
            "com.aliyun.autowonder.taskpackage.DaemonTaskPackageController",
            // Dispatch-scoped task data/identity endpoints authenticate with the executor token
            // through DaemonUploadAuthenticator and carry no logged-in workspace context.
            "com.aliyun.autowonder.taskdata.DaemonTaskDataController",
            "com.aliyun.autowonder.taskdata.DaemonWorkitemIdentityController",
            "com.aliyun.autowonder.user.AuthController",
            "com.aliyun.autowonder.workitem.DaemonCommentController"
    );

    // Exact protocol methods only. Worker identity is an active managed executor token +
    // binding/generation; control scopes use RuntimeMachineAuthFilter credentials in a usable
    // workspace. PUBLIC_SCRIPT returns catalog installer text only: enrollment still requires
    // a registration ticket. New methods are never exempted by controller or package.
    private static final java.util.Map<String, String> MACHINE_ENDPOINT_IDENTITIES = java.util.Map.ofEntries(
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#claim(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$ClaimRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#continuations(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$ContinuationRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#pausedCheckpoint(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionOwnershipService$PausedCheckpointRequest)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#prepared(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionOwnershipService$PreparedAttestation)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#recoveryPrepare(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$RecoveryRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#renew(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$GrantRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#stopped(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionOwnershipService$StopAttestation)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#transfer(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$TransferRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.ExecutionHttpController#verify(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.ExecutionHttpController$GrantRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.NativeTransportHttpController#admit(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.NativeTransportProtocol$AdmitRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.dispatch.NativeTransportHttpController#renew(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.dispatch.NativeTransportProtocol$RenewRequest)", "WORKER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeBootstrapController#script(java.lang.String)", "PUBLIC_SCRIPT"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeBootstrapController#maintenance(java.lang.String)", "PUBLIC_SCRIPT"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#clientMaintenance(javax.servlet.http.HttpServletRequest, java.lang.String)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#clientUpgrade(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeClientMaintenanceService$Upgrade)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#activate(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$CredentialRecovery)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#activeOperation(javax.servlet.http.HttpServletRequest)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#adopt(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Adopt)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#authorization(javax.servlet.http.HttpServletRequest, java.lang.String)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#bootstrap(javax.servlet.http.HttpServletRequest)", "BOOTSTRAP"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#commit(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Commit)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#commitProof(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationService$CommitProof)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#desired(javax.servlet.http.HttpServletRequest, java.lang.String, java.lang.String)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#disconnect(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Disconnect)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#enrollment(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeBootstrapService$EnrollmentRequest)", "REGISTRATION"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#failure(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationService$FailureReceipt)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#inventory(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Inventory)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#operation(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Operation)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#phase(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Phase)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#prepare(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$CredentialRecovery)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#prepareWorkers(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$PrepareWorkers)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#register(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Exchange)", "REGISTRATION"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#repairManifest(javax.servlet.http.HttpServletRequest, java.lang.String)", "BOOTSTRAP,MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#rotate(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$Rotation)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#status(javax.servlet.http.HttpServletRequest)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#stopProof(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationService$StopProof)", "MANAGER"),
            java.util.Map.entry("com.aliyun.autowonder.runtimeinstance.RuntimeControlController#storageHandoff(javax.servlet.http.HttpServletRequest, com.aliyun.autowonder.runtimeinstance.RuntimeControlController$StorageHandoff)", "MANAGER"));

    private static final Set<String> EXEMPT_METHODS = Set.of(
            // Exact text endpoints only. Both verify the scoped discussion grant and the owner's live membership.
            "com.aliyun.autowonder.approval.LocalDiscussionAgentController#read(java.lang.String, java.lang.String, java.lang.Long)",
            "com.aliyun.autowonder.approval.LocalDiscussionAgentController#post(java.lang.String, java.lang.String, "
                    + "com.aliyun.autowonder.approval.LocalDiscussionAgentService$Post)",
            // Feishu callbacks authenticate through FeishuCallbackSecurity using the binding's
            // verification token and, when configured, signature; no user workspace context exists.
            "com.aliyun.autowonder.integration.feishu.FeishuCallbackController#callback("
                    + "java.lang.Long, java.lang.String, java.lang.String, java.lang.String, java.lang.String)",
            // Platform shared group-chat callback: the config id only locates the platform
            // GROUP_CHAT credentials and FeishuCallbackSecurity still verifies the signature;
            // external callbacks carry no logged-in user's workspace context.
            "com.aliyun.autowonder.integration.feishu.FeishuCallbackController#groupCallback("
                    + "java.lang.Long, java.lang.String, java.lang.String, java.lang.String, java.lang.String)",
            // Notification application callback: it authenticates that application's own
            // credentials through FeishuCallbackSecurity and never enters a workspace context.
            "com.aliyun.autowonder.integration.feishu.FeishuCallbackController#notifyCallback("
                    + "java.lang.Long, java.lang.String, java.lang.String, java.lang.String, java.lang.String)",
            // WeCom smart-bot URL callback: anonymous platform endpoint that authenticates every
            // request through the callback's own verification token and AES message signature;
            // external callbacks carry no logged-in user's workspace context.
            "com.aliyun.autowonder.integration.wecom.WecomCallbackController#callback("
                    + "javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.branding.PlatformBrandingController#logo()",
            "com.aliyun.autowonder.branding.PlatformBrandingController#adminConfig()",
            "com.aliyun.autowonder.branding.PlatformBrandingController#publicConfig()",
            "com.aliyun.autowonder.branding.PlatformBrandingController#update("
                    + "com.aliyun.autowonder.branding.dto.UpdatePlatformBrandingRequest)",
            "com.aliyun.autowonder.branding.PlatformBrandingController#uploadLogo("
                    + "org.springframework.web.multipart.MultipartFile)",
            // Platform-admin management authorizes through SystemAdminService.requireSystemAdmin;
            // it is global, not workspace-scoped, so it stays outside the access ladder.
            "com.aliyun.autowonder.access.PlatformAdminController#list()",
            "com.aliyun.autowonder.access.PlatformAdminController#candidates(java.lang.String)",
            "com.aliyun.autowonder.access.PlatformAdminController#add("
                    + "com.aliyun.autowonder.access.dto.AddPlatformAdminRequest)",
            "com.aliyun.autowonder.access.PlatformAdminController#remove(java.lang.Long)",
            // 空间级看板是平台级/多空间只读聚合：授权由 SpaceDashboardService 按调用者可管理的空间集合
            // 判定（平台管理员 / owner / ADMIN 角色），与 token 绑定的当前工作空间无关，
            // 因此不进入工作区访问阶梯。
            "com.aliyun.autowonder.spacedashboard.SpaceDashboardController#overview("
                    + "java.lang.String, java.lang.String, java.lang.String, java.lang.String, java.lang.String)",
            // SSO 配置面与 PlatformAdminController 同源：SystemAdminService.requireSystemAdmin
            // 做全局平台管理员校验，不属于工作区访问阶梯。
            "com.aliyun.autowonder.auth.federation.FederationAdminController#listIdps()",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#createIdp("
                    + "com.aliyun.autowonder.auth.federation.dto.CreateIdpRequest)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#updateIdp("
                    + "java.lang.Long, com.aliyun.autowonder.auth.federation.dto.UpdateIdpRequest)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#deleteIdp(java.lang.Long)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#listConnections()",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#createConnection("
                    + "com.aliyun.autowonder.auth.federation.dto.CreateConnectionRequest)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#updateConnection("
                    + "java.lang.Long, com.aliyun.autowonder.auth.federation.dto.UpdateConnectionRequest)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#deleteConnection(java.lang.Long)",
            // 平台认证配置（注册开关与默认登录连接）与 SSO 配置面同源，由 requireSystemAdmin 把关。
            "com.aliyun.autowonder.auth.federation.FederationAdminController#authConfig()",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#updateAuthConfig("
                    + "com.aliyun.autowonder.auth.federation.dto.UpdatePlatformAuthConfigRequest)",
            // SSO 只读概览：与 PlatformImChannelConfigController#list 同为平台级全局配置读取，
            // 面向所有已登录用户且不进入工作区访问阶梯；管理端点仍由 requireSystemAdmin 把关。
            "com.aliyun.autowonder.auth.federation.FederationOverviewController#overview()",
            // The platform-wide executor auto-upgrade switch is a global deployment setting read from
            // application.yml, so the workspace ladder cannot express it; reading is open to any
            // signed-in user and there is no write endpoint.
            "com.aliyun.autowonder.executor.PlatformRuntimeAutoUpdateController#view()",
            // 平台级功能开关是全局配置（platform_feature_switch 无 tenant_id），不随空间切换：
            // 写端点由 SystemAdminService.requireSystemAdmin 鉴权，读端点对所有登录用户只读开放，
            // 与 PlatformImChannelConfigController 同款，因此不进入工作区访问阶梯。
            "com.aliyun.autowonder.feature.PlatformFeatureSwitchController#get()",
            "com.aliyun.autowonder.feature.PlatformFeatureSwitchController#update("
                    + "com.aliyun.autowonder.feature.dto.UpdateFeatureSwitchRequest)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#list()",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#updateFeishu("
                    + "com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#updateDingTalk("
                    + "com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest)",
            "com.aliyun.autowonder.integration.IntegrationCapabilityController#capabilities()",
            // Platform shared group-chat selection and configuration are global (one row for the
            // whole platform) and every endpoint authorizes through
            // SystemAdminService.requireSystemAdmin, so they stay outside the access ladder.
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#selection()",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#selectProvider("
                    + "com.aliyun.autowonder.im.dto.SelectImChannelRequest)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#groupChat(java.lang.String)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#updateGroupChat("
                    + "java.lang.String, com.aliyun.autowonder.im.dto.UpdateGroupChatConfigRequest)",
            // 企业微信共用平台级机器人配置：鉴权与选择语义同通知渠道，由 requireSystemAdmin 把关。
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#wecom()",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#updateWecom("
                    + "com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest)",
            // 整体渠道机器人配置同样是平台级全局配置，三个端点均逐次执行 requireSystemAdmin。
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#configuration(java.lang.String)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#previewImpact("
                    + "java.lang.String, com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest)",
            "com.aliyun.autowonder.im.PlatformImChannelConfigController#updateConfiguration("
                    + "java.lang.String, com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest)",
            "com.aliyun.autowonder.mcp.McpTokenController#issue("
                    + "com.aliyun.autowonder.mcp.dto.CreateMcpTokenRequest)",
            "com.aliyun.autowonder.mcp.McpTokenController#list()",
            "com.aliyun.autowonder.mcp.McpTokenController#revoke(java.lang.Long)",
            "com.aliyun.autowonder.mcp.McpTokenController#tools()",
            "com.aliyun.autowonder.mcp.McpTokenController#platformSkills()",
            "com.aliyun.autowonder.workspace.WorkspaceController#create("
                    + "com.aliyun.autowonder.workspace.dto.CreateWorkspaceRequest)",
            "com.aliyun.autowonder.workspace.WorkspaceController#mine()",
            "com.aliyun.autowonder.workspace.WorkspaceController#switchWorkspace(java.lang.Long)",
            "com.aliyun.autowonder.workspace.WorkspaceController#listAllWorkspaces("
                    + "java.lang.String, int, int)",
            "com.aliyun.autowonder.workspace.WorkspaceController#submitAccessRequest("
                    + "java.lang.Long, com.aliyun.autowonder.workspace.dto.SubmitAccessRequestBody)",
            "com.aliyun.autowonder.workspace.WorkspaceController#cancelAccessRequest("
                    + "java.lang.Long, java.lang.Long)",
            // Workspace lifecycle endpoints are addressed by path id from the workspace-select
            // page, and after a delete the caller's token workspace no longer passes AuthFilter.
            // @RequireWorkspaceAccess resolves against that token workspace, so annotating restore
            // or the recycle bin would make them permanently unreachable (F5.2). WorkspaceService
            // enforces owner / active-ADMIN / platform-admin against the target workspace instead.
            "com.aliyun.autowonder.workspace.WorkspaceController#update("
                    + "java.lang.Long, com.aliyun.autowonder.workspace.dto.WorkspaceUpdateRequest)",
            "com.aliyun.autowonder.workspace.WorkspaceController#delete(java.lang.Long)",
            "com.aliyun.autowonder.workspace.WorkspaceController#recycleBin("
                    + "java.lang.String, int, int)",
            "com.aliyun.autowonder.workspace.WorkspaceController#restore("
                    + "java.lang.Long, com.aliyun.autowonder.workspace.dto.RestoreWorkspaceRequest)",
            // Platform-level creation capability: a user without any workspace (or whose token
            // workspace is gone) must still be able to query status and request access.
            "com.aliyun.autowonder.workspace.WorkspaceController#myCreationRequest(boolean)",
            "com.aliyun.autowonder.workspace.WorkspaceController#requestCreationPermission()",
            "com.aliyun.autowonder.im.UserImIdentityController#list()",
            "com.aliyun.autowonder.im.UserImIdentityController#updateFeishu("
                    + "com.aliyun.autowonder.im.dto.UpdateUserImIdentityRequest)",
            "com.aliyun.autowonder.im.UserImIdentityController#testFeishu()",
            "com.aliyun.autowonder.im.UserImIdentityController#updateDingTalk("
                    + "com.aliyun.autowonder.im.dto.UpdateUserImIdentityRequest)",
            "com.aliyun.autowonder.im.UserImIdentityController#testDingTalk()",
            // 企业微信与钉钉/飞书同为平台级 IM 工号：端点按当前登录用户读写，渠道由平台统一配置。
            "com.aliyun.autowonder.im.UserImIdentityController#updateWeCom("
                    + "com.aliyun.autowonder.im.dto.UpdateUserImIdentityRequest)",
            "com.aliyun.autowonder.im.UserImIdentityController#testWeCom()",
            // Personal preferences are scoped to the authenticated user, not a workspace.
            // UserSettingController obtains userId only from the login context; DAO reads and
            // writes filter by that userId. Keep exemptions method-specific so new endpoints
            // still require an explicit access classification.
            "com.aliyun.autowonder.user.UserSettingController#list()",
            "com.aliyun.autowonder.user.UserSettingController#get(java.lang.String)",
            "com.aliyun.autowonder.user.UserSettingController#upsert("
                    + "java.lang.String, com.aliyun.autowonder.user.dto.UpsertUserSettingRequest)",
            "com.aliyun.autowonder.user.UserSettingController#delete(java.lang.String)",
            "com.aliyun.autowonder.user.UserAccountController#changePassword("
                    + "com.aliyun.autowonder.user.dto.ChangePasswordRequest)",
            "com.aliyun.autowonder.user.UserAccountController#getProfile()",
            "com.aliyun.autowonder.user.UserAccountController#updateProfile("
                    + "com.aliyun.autowonder.user.dto.UpdateProfileRequest)",
            "com.aliyun.autowonder.user.UserAccountController#initiateDeactivation("
                    + "com.aliyun.autowonder.user.dto.DeactivationRequest)",
            // 个人联邦身份（/api/users/me/federated-identities）：与 IM 身份绑定一样是
            // 登录用户私有数据，userId 只取自登录上下文，不经工作区。
            "com.aliyun.autowonder.auth.federation.FederatedIdentityController#list()",
            "com.aliyun.autowonder.auth.federation.FederatedIdentityController#claim("
                    + "com.aliyun.autowonder.auth.federation.dto.SsoTicketRequest)",
            "com.aliyun.autowonder.auth.federation.FederatedIdentityController#bindStart("
                    + "com.aliyun.autowonder.auth.federation.dto.SsoBindStartRequest)",
            "com.aliyun.autowonder.auth.federation.FederatedIdentityController#unbind(java.lang.Long)",
            // Platform-admin user management (like PlatformAdminController) authorizes through
            // SystemAdminService.requireSystemAdmin; it is global, not workspace-scoped, so every
            // endpoint stays outside the access ladder. Keep the exemptions method-specific so new
            // endpoints still require an explicit access classification.
            "com.aliyun.autowonder.user.UserAdminController#list("
                    + "java.lang.String, java.lang.String, java.lang.String, java.lang.Boolean, int, int)",
            // Platform-admin-only endpoints: requireSystemAdmin runs for every call and the
            // subject is a platform account, not the caller's workspace membership.
            "com.aliyun.autowonder.user.UserAdminController#reviewRegistration("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.RegistrationReviewRequest)",
            "com.aliyun.autowonder.user.UserAdminController#updateWorkspaceCreationPermission("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.WorkspaceCreationPermissionRequest)",
            "com.aliyun.autowonder.user.UserAdminController#detail(java.lang.Long)",
            "com.aliyun.autowonder.user.UserAdminController#updateProfile("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.UpdateProfileRequest)",
            "com.aliyun.autowonder.user.UserAdminController#resetPassword("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.AdminResetPasswordRequest)",
            "com.aliyun.autowonder.user.UserAdminController#delete("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.DeactivationRequest)",
            "com.aliyun.autowonder.user.UserAdminController#restore(java.lang.Long)",
            "com.aliyun.autowonder.user.UserAdminController#listWorkspaces(java.lang.Long)",
            "com.aliyun.autowonder.user.UserAdminController#addWorkspace("
                    + "java.lang.Long, com.aliyun.autowonder.user.dto.UserWorkspaceAddRequest)",
            "com.aliyun.autowonder.user.UserAdminController#updateWorkspaceLevel("
                    + "java.lang.Long, java.lang.Long, com.aliyun.autowonder.user.dto.UserWorkspaceLevelRequest)",
            "com.aliyun.autowonder.user.UserAdminController#removeWorkspace("
                    + "java.lang.Long, java.lang.Long)",
            "com.aliyun.autowonder.user.UserAdminController#listImIdentities(java.lang.Long)",
            "com.aliyun.autowonder.user.UserAdminController#updateImIdentity("
                    + "java.lang.Long, java.lang.String, com.aliyun.autowonder.im.dto.UpdateUserImIdentityRequest)",
            "com.aliyun.autowonder.user.UserAdminController#sendTestIm("
                    + "java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationAuthController#startWorkbench(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#conflicts(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryEventController#challenge(java.lang.Long, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.DirectoryEventController#receive(java.lang.Long, java.lang.String, java.util.Map, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#audit(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#schema(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#eventCredentials(java.lang.Long, com.aliyun.autowonder.auth.directory.DirectoryAdminController$EventCredentialRequest)",
            "com.aliyun.autowonder.auth.federation.FederationVerificationController#testLogin(java.lang.Long)",
            "com.aliyun.autowonder.auth.federation.FederationVerificationController#testCredentials(java.lang.Long, com.aliyun.autowonder.auth.federation.FederationVerificationController$Credentials)",
            "com.aliyun.autowonder.auth.federation.FederationVerificationController#verification(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.ScimController#resourceType(java.lang.Long, java.lang.String, java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#samlRedirectLogout(java.lang.Long, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#eventList(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#retryEvent(java.lang.Long, java.lang.Long, java.util.Map)",
            // 企业身份为平台级管理或协议入口。管理接口逐项校验系统管理员，
            // SCIM 按来源 Bearer 鉴权，凭据登录、宿主免登与登出各自核验可信会话/协议证明。
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#approve(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#check(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#configuration(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#create(com.aliyun.autowonder.auth.directory.dto.CreateDirectorySourceRequest)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#link(java.lang.Long, java.lang.String, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#proposals(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#reject(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#revoke(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#roleRules(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#roleTargets(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#rollback(java.lang.Long, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#run(java.lang.Long, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#runs(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#save(java.lang.Long, com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#saveRoleRules(java.lang.Long, com.aliyun.autowonder.auth.directory.DirectoryAdminController$RoleRulesRequest)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#targets(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectoryAdminController#token(java.lang.Long, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.auth.directory.ScimController#configuration(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.ScimController#create(java.lang.Long, java.lang.String, java.lang.String, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.ScimController#delete(java.lang.Long, java.lang.String, java.lang.String, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.ScimController#get(java.lang.Long, java.lang.String, java.lang.String, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.ScimController#list(java.lang.Long, java.lang.String, java.lang.String, java.lang.String, int, int)",
            "com.aliyun.autowonder.auth.directory.ScimController#patch(java.lang.Long, java.lang.String, java.lang.String, java.lang.String, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.ScimController#replace(java.lang.Long, java.lang.String, java.lang.String, java.lang.String, java.util.Map)",
            "com.aliyun.autowonder.auth.directory.ScimController#schema(java.lang.Long, java.lang.String, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.ScimController#schemas(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.directory.ScimController#types(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.federation.DirectoryCredentialController#credentials(java.lang.Long, com.aliyun.autowonder.auth.federation.DirectoryCredentialController$Credentials, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.auth.federation.FederationAdminController#reserveConnection(com.aliyun.autowonder.auth.federation.dto.CreateConnectionRequest)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#backChannel(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#casLogout(java.lang.Long, java.lang.String, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#logout(java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#logoutForm(java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#oidcCallback(java.lang.Long, java.lang.String)",
            "com.aliyun.autowonder.auth.federation.FederationLogoutController#samlLogout(java.lang.Long, java.util.Map)",
            "com.aliyun.autowonder.auth.federation.FederationMetadataController#discover(com.aliyun.autowonder.auth.federation.FederationMetadataController$DiscoveryRequest)",
            "com.aliyun.autowonder.auth.federation.FederationMetadataController#importMetadata(com.aliyun.autowonder.auth.federation.FederationMetadataController$MetadataRequest)",
            "com.aliyun.autowonder.auth.federation.NativeWorkbenchController#callback(java.lang.Long, com.aliyun.autowonder.auth.federation.NativeWorkbenchController$Callback)",
            "com.aliyun.autowonder.auth.federation.NativeWorkbenchController#start(java.lang.Long, com.aliyun.autowonder.auth.federation.NativeWorkbenchController$Start, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.auth.federation.SamlMetadataController#metadata(java.lang.Long)",
            // 目录来源与注册用户视图同属平台全局只读管理面，逐接口执行 requireSystemAdmin。
            "com.aliyun.autowonder.auth.directory.DirectorySourceController#sources()",
            "com.aliyun.autowonder.auth.directory.DirectorySourceController#source(java.lang.Long)",
            "com.aliyun.autowonder.auth.directory.DirectorySourceController#updateSource("
                    + "java.lang.Long, com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest)",
            "com.aliyun.autowonder.auth.directory.DirectorySourceController#snapshot(java.lang.Long)",
            "com.aliyun.autowonder.user.origin.UserOriginAdminController#registered("
                    + "java.lang.String, java.lang.String, java.lang.String, java.lang.Boolean, int, int)",
            // 邮箱验证入口发生在工作区上下文建立之前：注册用途匿名、个人资料用途由普通 JWT
            // 解析当前用户、受限用途只接受 15 分钟受限凭证；控制器自身按用途白名单授权，
            // 与 AuthController 同一信任边界，不进入工作区访问阶梯。
            "com.aliyun.autowonder.email.EmailVerificationController#policy()",
            "com.aliyun.autowonder.email.EmailVerificationController#sendCode("
                    + "com.aliyun.autowonder.email.dto.SendEmailCodeRequest, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.email.EmailVerificationController#verify("
                    + "com.aliyun.autowonder.email.dto.VerifyEmailCodeRequest, javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.email.EmailVerificationController#signOut("
                    + "javax.servlet.http.HttpServletRequest)",
            // 登录页匿名找回密码入口发生在工作区上下文建立之前：沿用 /api/auth/ 匿名白名单，
            // 每条接口在服务端重新核对邮箱验证总开关和账号资格，与 EmailVerificationController
            // 同一信任边界，不进入工作区访问阶梯。
            "com.aliyun.autowonder.user.PasswordResetController#administratorContacts("
                    + "javax.servlet.http.HttpServletResponse)",
            "com.aliyun.autowonder.user.PasswordResetController#lookupAccount("
                    + "com.aliyun.autowonder.user.dto.PasswordResetAccountLookupRequest, "
                    + "javax.servlet.http.HttpServletRequest, javax.servlet.http.HttpServletResponse)",
            "com.aliyun.autowonder.user.PasswordResetController#sendCode("
                    + "com.aliyun.autowonder.user.dto.PasswordResetSendCodeRequest, "
                    + "javax.servlet.http.HttpServletRequest)",
            "com.aliyun.autowonder.user.PasswordResetController#verify("
                    + "com.aliyun.autowonder.user.dto.PasswordResetVerifyRequest)",
            "com.aliyun.autowonder.user.PasswordResetController#confirm("
                    + "com.aliyun.autowonder.user.dto.PasswordResetConfirmRequest)",
            // 邮件发送配置与邮箱验证策略是平台级全局配置（单行表），所有端点均由
            // SystemAdminService.requireSystemAdmin 全局鉴权，与 PlatformFeatureSwitchController 同源。
            "com.aliyun.autowonder.email.MailSettingsController#get()",
            "com.aliyun.autowonder.email.MailSettingsController#save("
                    + "com.aliyun.autowonder.email.dto.UpdateMailSettingsRequest)",
            "com.aliyun.autowonder.email.MailSettingsController#test("
                    + "com.aliyun.autowonder.email.dto.TestMailRequest)",
            "com.aliyun.autowonder.email.PlatformEmailPolicyController#get()",
            "com.aliyun.autowonder.email.PlatformEmailPolicyController#update("
                    + "com.aliyun.autowonder.email.dto.UpdateEmailVerificationPolicyRequest)",
            // 强制验证通知重放同样是平台级运维入口，由 SystemAdminService 全局鉴权。
            "com.aliyun.autowonder.email.PlatformEmailPolicyController#replayNotifications(java.lang.Long)"
    );

    @Test
    void everyWorkspaceEndpointResolvesAnExplicitAccessLevelAndAction() {
        List<String> unclassified = new ArrayList<>();
        List<String> invalidActions = new ArrayList<>();

        for (Class<?> controller : restControllers()) {
            if (isControllerExemptFromWorkspaceAccess(controller)) {
                continue;
            }
            RequireWorkspaceAccess classAccess =
                    AnnotatedElementUtils.findMergedAnnotation(controller, RequireWorkspaceAccess.class);
            for (Method method : requestMappedMethods(controller)) {
                if ((EXEMPT_METHODS.contains(methodName(method)) || MACHINE_ENDPOINT_IDENTITIES.containsKey(methodName(method)))) {
                    continue;
                }
                RequireWorkspaceAccess methodAccess =
                        AnnotatedElementUtils.findMergedAnnotation(method, RequireWorkspaceAccess.class);
                RequireWorkspaceAccess resolvedAccess = methodAccess != null ? methodAccess : classAccess;
                if (resolvedAccess == null) {
                    unclassified.add(methodName(method));
                } else if (resolvedAccess.action().isBlank()
                        || DEFAULT_ACTION.equals(resolvedAccess.action())) {
                    invalidActions.add(methodName(method));
                }
            }
        }

        assertTrue(unclassified.isEmpty(),
                () -> "Workspace endpoints without @RequireWorkspaceAccess:\n"
                        + String.join("\n", unclassified));
        assertTrue(invalidActions.isEmpty(),
                () -> "Workspace endpoints without an explicit access action:\n"
                        + String.join("\n", invalidActions));
    }

    @Test
    void everyAnnotatedControllerMapsToAWorkspaceDomain() {
        List<String> unmapped = new ArrayList<>();

        for (Class<?> controller : restControllers()) {
            RequireWorkspaceAccess classAccess =
                    AnnotatedElementUtils.findMergedAnnotation(controller, RequireWorkspaceAccess.class);
            boolean annotated = classAccess != null;
            for (Method method : requestMappedMethods(controller)) {
                if (AnnotatedElementUtils.findMergedAnnotation(method, RequireWorkspaceAccess.class) != null) {
                    annotated = true;
                    break;
                }
            }
            if (annotated && WorkspaceDomain.of(controller) == null) {
                unmapped.add(controller.getName());
            }
        }

        assertTrue(unmapped.isEmpty(),
                () -> "Controllers without a WorkspaceDomain package mapping:\n"
                        + String.join("\n", unmapped));
    }

    @Test
    void everySourceActionHasExplicitPairedFiniteResourcesWithoutChangingExemptions() throws Exception {
        java.util.Properties zh = new java.util.Properties();
        java.util.Properties en = new java.util.Properties();
        try (var reader = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources/i18n/messages_zh_CN.properties"))) { zh.load(reader); }
        try (var reader = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources/i18n/messages_en_US.properties"))) { en.load(reader); }
        var sourceControllers = new java.util.LinkedHashSet<>(restControllers());
        // Spring skips this optional legacy API when disabled; its source actions still need resources.
        sourceControllers.add(com.aliyun.autowonder.memory.MemoryController.class);
        for (Class<?> controller : sourceControllers) {
            var annotations = new java.util.ArrayList<RequireWorkspaceAccess>();
            var type = controller.getDeclaredAnnotation(RequireWorkspaceAccess.class);
            if (type != null) annotations.add(type);
            for (Method method : declaredMethods(controller)) {
                var annotation = method.getDeclaredAnnotation(RequireWorkspaceAccess.class);
                if (annotation != null) annotations.add(annotation);
            }
            for (var annotation : annotations) {
                String key = annotation.actionKey();
                assertTrue(key.startsWith("access.action."), controller.getName());
                assertEquals(annotation.action(), zh.getProperty(key), key);
                assertNotNull(en.getProperty(key), key);
                assertTrue(!en.getProperty(key).isBlank(), key);
                assertTrue(!en.getProperty(key).matches(".*[\\u4e00-\\u9fff].*"), key);
            }
        }
        assertEquals(DEFAULT_ACTION, zh.getProperty("access.action.workspace_resources"));
        assertEquals("access Workspace resources", en.getProperty("access.action.workspace_resources"));
    }

    @Test
    void specialAccessLevelMatrixIsExplicitlyClassified() {
        // 执行器运维操作由 READ_WRITE 级 + 角色 EXECUTOR 只读域治理；
        // 令牌与启动命令携带凭证语义，仍收在管理员边界内。
        assertAccess(ExecutorController.class, "create", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "restart", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "update", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "updateAll", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "delete", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "updateLaunchConfig", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "updateModelUpgradePolicy", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ExecutorController.class, "getLaunchConfig", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ExecutorController.class, "list", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ExecutorController.class, "listAll", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ExecutorController.class, "getModelCatalog", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ExecutorController.class, "getModelUpgradePolicy", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ExecutorController.class, "getToken", WorkspaceAccessLevel.ADMIN);
        assertAccess(ExecutorController.class, "buildLaunchCommand", WorkspaceAccessLevel.ADMIN);
        assertAccess(ExecutorController.class, "saveLaunchCommand", WorkspaceAccessLevel.ADMIN);
        assertAccess(ExecutorController.class, "applyLaunchCommand", WorkspaceAccessLevel.READ_WRITE);

        assertAccess(SystemSettingController.class, "listByGroup", WorkspaceAccessLevel.ADMIN);
        assertAccess(SystemSettingController.class, "updateGroup", WorkspaceAccessLevel.ADMIN);

        assertAccess(AoneIntegrationController.class, "testConnection", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "createBinding", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "listBindings", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "searchProjects", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "listMembers", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "syncNow", WorkspaceAccessLevel.ADMIN);
        assertAccess(AoneIntegrationController.class, "dispatchNow", WorkspaceAccessLevel.ADMIN);

        assertAccess(DingTalkBindingController.class, "list", WorkspaceAccessLevel.ADMIN);
        assertAccess(DingTalkBindingController.class, "get", WorkspaceAccessLevel.ADMIN);
        assertAccess(DingTalkBindingController.class, "create", WorkspaceAccessLevel.ADMIN);
        assertAccess(DingTalkBindingController.class, "update", WorkspaceAccessLevel.ADMIN);
        assertAccess(DingTalkBindingController.class, "delete", WorkspaceAccessLevel.ADMIN);

        assertAccess(AiUsageController.class, "listUsage", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(AiUsageController.class, "getQuota", WorkspaceAccessLevel.ADMIN);
        assertAccess(AiUsageController.class, "updateQuota", WorkspaceAccessLevel.ADMIN);

        assertAccess(ArtifactController.class, "listByWorkitem", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ArtifactController.class, "listRequirementDocuments", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ArtifactController.class, "download", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ArtifactController.class, "preview", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(ArtifactController.class, "uploadRequirementDocuments", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(ArtifactController.class, "deleteRequirementDocument", WorkspaceAccessLevel.READ_WRITE);

        assertAccess(WorkitemController.class, "create", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "transition", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "assign", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "updateContent", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "delete", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "listRecycled", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "restore", WorkspaceAccessLevel.READ_WRITE);
        assertAccess(WorkitemController.class, "addComment", WorkspaceAccessLevel.READ_WRITE);

        assertAccess(WorkspaceController.class, "listMembers", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(WorkspaceController.class, "currentMembership", WorkspaceAccessLevel.READ_ONLY);
        assertAccess(WorkspaceController.class, "searchMemberCandidates", WorkspaceAccessLevel.ADMIN);
        assertAccess(WorkspaceController.class, "addMember", WorkspaceAccessLevel.ADMIN);
        assertAccess(WorkspaceController.class, "removeMember", WorkspaceAccessLevel.ADMIN);
        assertAccess(WorkspaceController.class, "updateMemberRole", WorkspaceAccessLevel.ADMIN);
        assertAccess(WorkspaceController.class, "updateMemberIdentityTags", WorkspaceAccessLevel.ADMIN);
        assertAccess(WorkspaceController.class, "transferOwner", WorkspaceAccessLevel.ADMIN);

        assertAccess(ImChannelPublicController.class, "groupConfig", WorkspaceAccessLevel.READ_ONLY);
    }

    @Test
    void allowlistedChannelsStayOutsideWorkspaceAccessLadder() {
        List<String> annotatedExemptions = new ArrayList<>();

        for (Class<?> controller : restControllers()) {
            RequireWorkspaceAccess classAccess =
                    AnnotatedElementUtils.findMergedAnnotation(controller, RequireWorkspaceAccess.class);
            if (EXEMPT_CONTROLLERS.contains(controller.getName()) && classAccess != null) {
                annotatedExemptions.add(controller.getName());
            }
            for (Method method : requestMappedMethods(controller)) {
                boolean exempt = EXEMPT_CONTROLLERS.contains(controller.getName())
                        || (EXEMPT_METHODS.contains(methodName(method)) || MACHINE_ENDPOINT_IDENTITIES.containsKey(methodName(method)));
                RequireWorkspaceAccess methodAccess =
                        AnnotatedElementUtils.findMergedAnnotation(method, RequireWorkspaceAccess.class);
                if (exempt && (classAccess != null || methodAccess != null)) {
                    annotatedExemptions.add(methodName(method));
                }
            }
        }

        assertTrue(annotatedExemptions.isEmpty(),
                () -> "Allowlisted endpoints unexpectedly using @RequireWorkspaceAccess:\n"
                        + String.join("\n", annotatedExemptions));
    }

    @Test
    void globalPlatformManagementEndpointsStayOutsideWorkspaceAccessLadder() {
        assertExempt(PlatformBrandingController.class, "adminConfig");
        assertExempt(PlatformBrandingController.class, "update");
        assertExempt(PlatformBrandingController.class, "uploadLogo");
        assertExempt(PlatformFeatureSwitchController.class, "get");
        assertExempt(PlatformFeatureSwitchController.class, "update");
        assertExempt(PlatformImChannelConfigController.class, "list");        assertExempt(PlatformImChannelConfigController.class, "updateDingTalk");
        assertExempt(PlatformImChannelConfigController.class, "selection");
        assertExempt(PlatformImChannelConfigController.class, "selectProvider");
        assertExempt(PlatformImChannelConfigController.class, "groupChat");
        assertExempt(PlatformImChannelConfigController.class, "updateGroupChat");
        assertExempt(PlatformImChannelConfigController.class, "configuration");
        assertExempt(PlatformImChannelConfigController.class, "previewImpact");
        assertExempt(PlatformImChannelConfigController.class, "updateConfiguration");
        assertExempt(PlatformAdminController.class, "list");
        assertExempt(PlatformAdminController.class, "candidates");
        assertExempt(PlatformAdminController.class, "add");
        assertExempt(PlatformAdminController.class, "remove");
    }

    @Test
    void workspaceLifecycleEndpointsStayOutsideWorkspaceAccessLadder() {
        assertExempt(WorkspaceController.class, "update");
        assertExempt(WorkspaceController.class, "delete");
        assertExempt(WorkspaceController.class, "recycleBin");
        assertExempt(WorkspaceController.class, "restore");
    }

    @Test
    void feishuPlatformCallbacksStayOutsideWorkspaceAccessLadder() {
        assertExempt(FeishuCallbackController.class, "callback");
        assertExempt(FeishuCallbackController.class, "groupCallback");
        assertExempt(FeishuCallbackController.class, "notifyCallback");
    }

    @Test
    void wecomPlatformCallbacksStayOutsideWorkspaceAccessLadder() {
        assertExempt(WecomCallbackController.class, "callback");
    }

    @Test
    void everyMachineExemptionHasAnExactAuthenticatedRouteAndRejectsForeignIdentity() throws Exception {
        var instances = org.mockito.Mockito.mock(com.aliyun.autowonder.runtimeinstance.RuntimeInstanceService.class);
        var spaces = org.mockito.Mockito.mock(com.aliyun.autowonder.workspace.WorkspaceDao.class);
        org.mockito.Mockito.when(spaces.countUsable(7L)).thenReturn(1L);
        var machine = new com.aliyun.autowonder.runtimeinstance.RuntimeMachineAuthFilter(instances, spaces);
        var executors = org.mockito.Mockito.mock(com.aliyun.autowonder.executor.ExecutorDao.class);
        var tokens = org.mockito.Mockito.mock(com.aliyun.autowonder.executor.TokenService.class);
        var row = new com.aliyun.autowonder.executor.ExecutorDO();
        row.setId(20L); row.setTenantId(7L); row.setManagementMode("managed");
        row.setRuntimeInstanceId(10L); row.setWorkerGeneration(3L); row.setTokenRef("encrypted-worker");
        org.mockito.Mockito.when(executors.findById(20L)).thenReturn(row);
        org.mockito.Mockito.when(tokens.validate("encrypted-worker", "worker")).thenReturn(true);
        var worker = new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter(executors, tokens, spaces,
                new com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        var seen = new java.util.HashSet<String>();
        for (Class<?> controller : restControllers()) {
            for (Method method : requestMappedMethods(controller)) {
                String identity = MACHINE_ENDPOINT_IDENTITIES.get(methodName(method));
                if (identity == null) continue;
                seen.add(methodName(method));
                var mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                var parent = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
                String path = (parent == null ? "" : parent.value()[0]) + mapping.value()[0];
                path = path.replace("{id}", "20").replace("{digest}", "a".repeat(64));
                String verb = mapping.method()[0].name();
                assertTrue(EXEMPT_METHODS.contains(methodName(method)) == false,
                        "machine exemptions must remain separately audited");
                if (identity.equals("PUBLIC_SCRIPT")) {
                    assertTrue(Set.of("GET /api/daemon/runtime-bootstrap/{os}", "GET /api/daemon/runtime-bootstrap/maintenance/{os}").contains(verb + " " + path));
                    continue; // credential-free catalog text; no instance identity or mutation
                }
                javax.servlet.Filter filter = identity.equals("WORKER") ? worker : machine;
                var anonymous = new org.springframework.mock.web.MockHttpServletRequest(verb, path);
                var denied = new org.springframework.mock.web.MockHttpServletResponse();
                filter.doFilter(anonymous, denied, (r, out) -> org.junit.jupiter.api.Assertions.fail("anonymous protocol call"));
                assertEquals(401, denied.getStatus(), methodName(method));
                for (String presented : List.of("WORKER", "REGISTRATION", "BOOTSTRAP", "MANAGER", "USER")) {
                    var request = new org.springframework.mock.web.MockHttpServletRequest(verb, path);
                    request.addHeader("Authorization", "Bearer " + (presented.equals("WORKER") ? "worker" : presented));
                    request.addHeader("X-Executor-Id", "20");
                    if (!identity.equals("WORKER")) {
                        if (presented.equals("WORKER") || presented.equals("USER")) {
                            org.mockito.Mockito.doThrow(new SecurityException("foreign credential")).when(instances)
                                    .authenticate(org.mockito.ArgumentMatchers.anyString());
                            org.mockito.Mockito.doThrow(new SecurityException("foreign credential")).when(instances)
                                    .authenticateActivation(org.mockito.ArgumentMatchers.anyString());
                            org.mockito.Mockito.doThrow(new SecurityException("foreign credential")).when(instances).authenticateInitial(org.mockito.ArgumentMatchers.anyString());
                        } else {
                            var principal = new com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.InstanceAuth(
                                    7L, 10L, 7L, com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.Scope.valueOf(presented));
                            org.mockito.Mockito.doReturn(principal).when(instances).authenticate(org.mockito.ArgumentMatchers.anyString());
                            org.mockito.Mockito.doReturn(principal).when(instances).authenticateActivation(org.mockito.ArgumentMatchers.anyString());
                            org.mockito.Mockito.doReturn(principal).when(instances).authenticateInitial(org.mockito.ArgumentMatchers.anyString());
                        }
                    }
                    var response = new org.springframework.mock.web.MockHttpServletResponse();
                    var called = new java.util.concurrent.atomic.AtomicBoolean();
                    filter.doFilter(request, response, (r, out) -> {
                        called.set(true);
                        String attribute = identity.equals("WORKER")
                                ? com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.PRINCIPAL
                                : com.aliyun.autowonder.runtimeinstance.RuntimeMachineAuthFilter.PRINCIPAL;
                        assertNotNull(r.getAttribute(attribute));
                    });
                    var allowedRoles = Set.of(identity.split(","));
                    assertTrue(Set.of("WORKER", "REGISTRATION", "BOOTSTRAP", "MANAGER").containsAll(allowedRoles));
                    assertEquals(allowedRoles.contains(presented), called.get(), methodName(method) + " / " + presented);
                    assertEquals(allowedRoles.contains(presented) ? 200
                            : identity.equals("WORKER") || presented.equals("WORKER") || presented.equals("USER") ? 401 : 403,
                            response.getStatus(), methodName(method) + " / " + presented);
                }
            }
        }
        assertEquals(MACHINE_ENDPOINT_IDENTITIES.keySet(), seen, "no stale exemptions");
    }

    @Test
    void anonymousPasswordResetEndpointsStayOutsideWorkspaceAccessLadder() {
        assertExempt(PasswordResetController.class, "administratorContacts");
        assertExempt(PasswordResetController.class, "lookupAccount");
        assertExempt(PasswordResetController.class, "sendCode");
        assertExempt(PasswordResetController.class, "verify");
        assertExempt(PasswordResetController.class, "confirm");
    }

    private boolean isControllerExemptFromWorkspaceAccess(Class<?> controller) {
        return EXEMPT_CONTROLLERS.contains(controller.getName());
    }

    private static String defaultAction() {
        try {
            return (String) RequireWorkspaceAccess.class
                    .getDeclaredMethod("action")
                    .getDefaultValue();
        } catch (NoSuchMethodException e) {
            throw new AssertionError("Could not inspect @RequireWorkspaceAccess action default", e);
        }
    }

    private void assertAccess(
            Class<?> controller, String methodName, WorkspaceAccessLevel expectedLevel) {
        Method method = mappedMethod(controller, methodName);
        RequireWorkspaceAccess methodAccess =
                AnnotatedElementUtils.findMergedAnnotation(method, RequireWorkspaceAccess.class);
        RequireWorkspaceAccess access = methodAccess != null
                ? methodAccess
                : AnnotatedElementUtils.findMergedAnnotation(controller, RequireWorkspaceAccess.class);
        assertNotNull(access, () -> methodName(method) + " should require workspace access");
        assertEquals(expectedLevel, access.value(), methodName(method));
    }

    private void assertExempt(Class<?> controller, String methodName) {
        Method method = mappedMethod(controller, methodName);
        assertTrue((EXEMPT_METHODS.contains(methodName(method)) || MACHINE_ENDPOINT_IDENTITIES.containsKey(methodName(method))),
                () -> methodName(method) + " should be explicitly allowlisted");
        assertTrue(AnnotatedElementUtils.findMergedAnnotation(
                        method, RequireWorkspaceAccess.class) == null,
                () -> methodName(method) + " should stay outside workspace access");
    }

    private Method mappedMethod(Class<?> controller, String name) {
        List<Method> matches = requestMappedMethods(controller).stream()
                .filter(method -> method.getName().equals(name))
                .toList();
        assertEquals(1, matches.size(),
                () -> controller.getName() + "#" + name + " should identify one mapped method");
        return matches.get(0);
    }

    private List<Class<?>> restControllers() {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        return scanner.findCandidateComponents(BASE_PACKAGE).stream()
                .map(BeanDefinition::getBeanClassName)
                .map(this::loadClass)
                // Inspect production controllers, not nested REST fixtures from test-classes.
                .filter(type -> type.getProtectionDomain().getCodeSource().getLocation().equals(
                        RequireWorkspaceAccess.class.getProtectionDomain().getCodeSource().getLocation()))
                .sorted(Comparator.comparing(Class::getName))
                .toList();
    }

    private Class<?> loadClass(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException e) {
            throw new AssertionError("Could not load REST controller " + className, e);
        }
    }

    private List<Method> requestMappedMethods(Class<?> controller) {
        return declaredMethods(controller).stream()
                .filter(method -> AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class))
                .toList();
    }

    private List<Method> declaredMethods(Class<?> controller) {
        return Arrays.stream(controller.getDeclaredMethods())
                .sorted(Comparator.comparing(this::methodName))
                .toList();
    }

    private String methodName(Method method) {
        String parameterTypes = Arrays.stream(method.getParameterTypes())
                .map(Class::getName)
                .collect(Collectors.joining(", "));
        return method.getDeclaringClass().getName()
                + "#" + method.getName() + "(" + parameterTypes + ")";
    }
}
