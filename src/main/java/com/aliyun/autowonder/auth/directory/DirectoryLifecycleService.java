package com.aliyun.autowonder.auth.directory;

import org.springframework.stereotype.Service;

import java.util.Date;

@Service
public class DirectoryLifecycleService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.user.UserDao users;

    private final DirectoryWriteDao dao;

    public DirectoryLifecycleService(DirectoryWriteDao dao) {
        this.dao = dao;
    }

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockForCredentialOperation(Long userId, Date issuedAt) {
        var user = users.lockById(userId);
        if (user == null || !com.aliyun.autowonder.user.UserAccountStates.isActive(user))
            throw new com.aliyun.autowonder.common.error.BizException(
                    com.aliyun.autowonder.common.error.ErrorCode.DEACTIVATION_ACCOUNT_DISABLED);
        for (var suspension : dao.lockSuspensions(userId)) {
            if (Integer.valueOf(1).equals(suspension.getActive())
                    || suspension.getRevokedAt() != null
                            && (issuedAt == null || !issuedAt.after(suspension.getRevokedAt())))
                throw new com.aliyun.autowonder.common.error.BizException(
                        com.aliyun.autowonder.common.error.ErrorCode.DEACTIVATION_ACCOUNT_DISABLED);
        }
    }

    public boolean isSuspended(Long userId) {
        return userId != null && dao.suspensionCount(userId) > 0;
    }

    /** 复职不复活旧凭据：调用者以受信签发时间与本吊销水位比较。 */
    public Date revokedAt(Long userId) {
        return userId == null ? null : dao.revokedAt(userId);
    }

    public boolean revoked(Long userId, Date issuedAt) {
        Date revoked = revokedAt(userId);
        return revoked != null && (issuedAt == null || !issuedAt.after(revoked));
    }
}
