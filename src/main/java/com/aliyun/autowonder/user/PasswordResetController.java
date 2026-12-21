package com.aliyun.autowonder.user;

import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.email.EmailCodeService;
import com.aliyun.autowonder.email.dto.SendEmailCodeResponse;
import com.aliyun.autowonder.user.dto.PasswordResetAccountLookupRequest;
import com.aliyun.autowonder.user.dto.PasswordResetAccountLookupVO;
import com.aliyun.autowonder.user.dto.PasswordResetAdministratorContactsVO;
import com.aliyun.autowonder.user.dto.PasswordResetConfirmRequest;
import com.aliyun.autowonder.user.dto.PasswordResetConfirmResponse;
import com.aliyun.autowonder.user.dto.PasswordResetSendCodeRequest;
import com.aliyun.autowonder.user.dto.PasswordResetVerifyRequest;
import com.aliyun.autowonder.user.dto.PasswordResetVerifyResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * 登录页匿名找回密码入口。匿名访问依赖既有 {@code /api/auth/} 白名单；
 * 每条接口都在服务端重新核对普通密码登录开关、邮箱验证总开关和账号资格，
 * 关闭普通密码登录时五类入口一并拒绝。
 */
@RestController
@RequestMapping("/api/auth/password-reset")
public class PasswordResetController {

    private final PasswordResetService passwordResetService;

    public PasswordResetController(PasswordResetService passwordResetService) {
        this.passwordResetService = passwordResetService;
    }

    @GetMapping("/administrator-contacts")
    public Result<PasswordResetAdministratorContactsVO> administratorContacts(HttpServletResponse httpResponse) {
        httpResponse.setHeader("Cache-Control", "no-store");
        PasswordResetAdministratorContactsVO response = new PasswordResetAdministratorContactsVO();
        response.setAdministratorContacts(passwordResetService.administratorContacts());
        return Result.ok(response);
    }

    @PostMapping("/account-lookup")
    public Result<PasswordResetAccountLookupVO> lookupAccount(
            @RequestBody(required = false) PasswordResetAccountLookupRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        httpResponse.setHeader("Cache-Control", "no-store");
        PasswordResetService.LookupResult result = passwordResetService.lookupAccount(
                request == null ? null : request.getEmail(), clientIp(httpRequest));
        PasswordResetAccountLookupVO response = new PasswordResetAccountLookupVO();
        response.setFound(result.found());
        response.setUsername(result.username());
        response.setCanReset(result.canReset());
        return Result.ok(response);
    }

    @PostMapping("/codes")
    public Result<SendEmailCodeResponse> sendCode(
            @RequestBody(required = false) PasswordResetSendCodeRequest request,
            HttpServletRequest httpRequest) {
        EmailCodeService.Challenge challenge = passwordResetService.sendCode(
                request == null ? null : request.getEmail(), clientIp(httpRequest));
        SendEmailCodeResponse response = new SendEmailCodeResponse();
        response.setChallengeId(challenge.challengeId());
        response.setResendAt(challenge.resendAt());
        response.setExpiresAt(challenge.expiresAt());
        return Result.ok(response);
    }

    @PostMapping("/verify")
    public Result<PasswordResetVerifyResponse> verify(
            @RequestBody(required = false) PasswordResetVerifyRequest request) {
        PasswordResetVerifyResponse response = new PasswordResetVerifyResponse();
        response.setResetProof(passwordResetService.verifyCode(
                request == null ? null : request.getEmail(),
                request == null ? null : request.getChallengeId(),
                request == null ? null : request.getCode()));
        return Result.ok(response);
    }

    @PostMapping("/confirm")
    public Result<PasswordResetConfirmResponse> confirm(
            @RequestBody(required = false) PasswordResetConfirmRequest request) {
        PasswordResetConfirmResponse response = new PasswordResetConfirmResponse();
        response.setUsername(passwordResetService.confirmReset(
                request == null ? null : request.getEmail(),
                request == null ? null : request.getResetProof(),
                request == null ? null : request.getNewPassword()));
        return Result.ok(response);
    }

    private String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}