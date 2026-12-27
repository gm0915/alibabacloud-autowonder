package com.aliyun.autowonder.context;


import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.log.BizLog;
import com.aliyun.autowonder.workspace.WorkspaceMemberDO;

public class AutoWonderContext {

    private AutoWonderContext() {}

    private static ThreadLocal<AutoWonderContext> threadLocalContext = ThreadLocal.withInitial(AutoWonderContext::new);

    private String requestId;

    private String traceId;

    private String operation;

    private Long userId;

    private Long currentWorkspaceId;

    private WorkspaceAccessLevel workspaceAccessLevel;

    private WorkspaceMemberDO workspaceMember;

    /** 本次请求令牌绑定的可信认证方式；缺失时按 PASSWORD 处理。 */
    private AuthMethod authMethod = AuthMethod.PASSWORD;

    /** 本次请求令牌绑定的企业会话标识；重签令牌时必须原样保留，撤销与水印校验依赖它。 */
    private String sessionId;

    /** 本次请求令牌绑定的原始认证时间；重签令牌时必须原样保留，避免目录复职水位误放行。 */
    private java.util.Date sessionIssuedAt;

    private Boolean debug;

    private BizLog bizLog;

    private ResponseContext responseContext = new ResponseContext();

    public static AutoWonderContext get() {
        return threadLocalContext.get();
    }

    public static void destroy() {
        threadLocalContext.remove();
    }

    public static void setContext(AutoWonderContext context) {
        threadLocalContext.set(context);
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public BizLog getBizLog() {
        return bizLog;
    }

    public void setBizLog(BizLog bizLog) {
        this.bizLog = bizLog;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public Long getCurrentWorkspaceId() {
        return currentWorkspaceId;
    }

    public void setCurrentWorkspaceId(Long currentWorkspaceId) {
        this.currentWorkspaceId = currentWorkspaceId;
    }

    public WorkspaceAccessLevel getWorkspaceAccessLevel() {
        return workspaceAccessLevel;
    }

    public void setWorkspaceAccessLevel(WorkspaceAccessLevel workspaceAccessLevel) {
        this.workspaceAccessLevel = workspaceAccessLevel;
    }

    public WorkspaceMemberDO getWorkspaceMember() {
        return workspaceMember;
    }

    public void setWorkspaceMember(WorkspaceMemberDO workspaceMember) {
        this.workspaceMember = workspaceMember;
    }

    public AuthMethod getAuthMethod() {
        return authMethod;
    }

    public void setAuthMethod(AuthMethod authMethod) {
        this.authMethod = authMethod == null ? AuthMethod.PASSWORD : authMethod;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public java.util.Date getSessionIssuedAt() {
        return sessionIssuedAt;
    }

    public void setSessionIssuedAt(java.util.Date sessionIssuedAt) {
        this.sessionIssuedAt = sessionIssuedAt;
    }

    public void setDebug(String debug) {
        this.debug = Boolean.valueOf(debug);
    }

    public Boolean getDebug() {
        return debug;
    }

    public ResponseContext getResponseContext() {
        return responseContext;
    }
}
