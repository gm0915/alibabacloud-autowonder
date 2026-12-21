package com.aliyun.autowonder.auth.jwt;

import com.aliyun.autowonder.auth.session.AuthMethod;

public class TokenPayload {
    private java.util.Date sessionIssuedAt;
    public java.util.Date getSessionIssuedAt() { return sessionIssuedAt == null ? issuedAt : sessionIssuedAt; }
    public void setSessionIssuedAt(java.util.Date value) { this.sessionIssuedAt = value; }
    private java.util.Date issuedAt;
    public java.util.Date getIssuedAt() { return issuedAt; }
    public void setIssuedAt(java.util.Date issuedAt) { this.issuedAt = issuedAt; }
    private String sessionId;
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    private Long userId;
    private Long currentWorkspaceId;
    private String jti;
    private AuthMethod authMethod = AuthMethod.PASSWORD;

    public TokenPayload() {}

    public TokenPayload(Long userId, Long currentWorkspaceId, String jti) {
        this(userId, currentWorkspaceId, jti, AuthMethod.PASSWORD);
    }

    public TokenPayload(Long userId, Long currentWorkspaceId, String jti, AuthMethod authMethod) {
        this.userId = userId;
        this.currentWorkspaceId = currentWorkspaceId;
        this.jti = jti;
        this.authMethod = authMethod == null ? AuthMethod.PASSWORD : authMethod;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getCurrentWorkspaceId() { return currentWorkspaceId; }
    public void setCurrentWorkspaceId(Long currentWorkspaceId) { this.currentWorkspaceId = currentWorkspaceId; }
    public String getJti() { return jti; }
    public void setJti(String jti) { this.jti = jti; }
    public AuthMethod getAuthMethod() { return authMethod; }
    public void setAuthMethod(AuthMethod authMethod) {
        this.authMethod = authMethod == null ? AuthMethod.PASSWORD : authMethod;
    }
}