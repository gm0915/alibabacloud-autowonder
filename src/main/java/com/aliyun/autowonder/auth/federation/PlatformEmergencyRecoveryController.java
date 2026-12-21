package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.federation.dto.EmergencyRecoveryRequest;
import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.common.result.Result;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;

/**
 * 管理员救援入口：/api/auth/** 匿名白名单的一部分，但普通登录页不引用、不渲染此入口。
 * 只接受平台管理员本地密码，回滚登录策略到可用状态，不签发普通会话。
 */
@RestController
@RequestMapping("/api/auth/emergency")
public class PlatformEmergencyRecoveryController {

    private final PlatformEmergencyRecoveryService recoveryService;

    public PlatformEmergencyRecoveryController(PlatformEmergencyRecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @PostMapping("/login-policy")
    public Result<PlatformAuthConfigVO> recoverLoginPolicy(
            @RequestBody(required = false) EmergencyRecoveryRequest request,
            HttpServletRequest httpRequest) {
        String username = request == null ? null : request.getUsername();
        String password = request == null ? null : request.getPassword();
        return Result.ok(recoveryService.recoverPasswordLogin(
                username, password, httpRequest.getRemoteAddr()));
    }
}