package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class RuntimeBootstrapRecoveryTest {
    @AfterEach void clearLocale() { LocaleContextHolder.resetLocaleContext(); RequestContextHolder.resetRequestAttributes(); }
    @Test void exchangedRegistrationKeepsConflictStatusAndProvidesInitializationRecovery() {
        var exception = new RuntimeInstanceService.InitializationRequired();
        var response = new RuntimeControlExceptionHandler().initializationRequired(exception);
        assertEquals(409,response.getStatusCode().value());
        var body = (Result<?>) response.getBody();
        assertNotNull(body);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(),body.getCode());
        assertTrue(body.getMessage().contains("重新初始化（重新安装）"));
        assertEquals(java.util.Map.of("recoveryAction","INITIALIZE_CONNECTION"),body.getData());
        assertEquals("instance already registered; generate a replacement initialization command",exception.getMessage());
    }
    @Test void englishRequestGetsTheSameRecoveryActionAndConflictStatus() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        LocaleContextHolder.setLocale(java.util.Locale.US);
        var response = new RuntimeControlExceptionHandler().initializationRequired(new RuntimeInstanceService.InitializationRequired());
        assertEquals(409,response.getStatusCode().value());
        var body = (Result<?>) response.getBody();
        assertEquals("This runtime has already registered. The first-registration command cannot be regenerated. Open its details and use Reinitialize (reinstall) to generate a new installation command.",body.getMessage());
        assertEquals(java.util.Map.of("recoveryAction","INITIALIZE_CONNECTION"),body.getData());
    }
    @Test void genericStateConflictRemainsUnchanged() {
        var response = new RuntimeControlExceptionHandler().conflict(new IllegalStateException("private diagnostic"));
        assertEquals(409,response.getStatusCode().value());
        assertFalse(((Result<?>) response.getBody()).getMessage().contains("private diagnostic"));
    }
    @Test void changedLocalSelectionExplainsDirectoryRetryWithoutExposingPrivateDiagnostic() {
        var exception=new RuntimeInstanceService.EnrollmentSelectionChanged("reinstallation distribution changed; issue a new command");
        var response=new RuntimeControlExceptionHandler().enrollmentSelectionChanged(exception);
        var body=(Result<?>) response.getBody();
        assertEquals(409,response.getStatusCode().value());assertNotNull(body);
        assertEquals(ErrorCode.PARAM_INVALID.getCode(),body.getCode());
        assertTrue(body.getMessage().contains("切换安装目录"));
        assertTrue(body.getMessage().contains("本次尚未交换注册凭据"));
        assertTrue(body.getMessage().contains("重新初始化（重新安装）"));
        assertEquals(java.util.Map.of("recoveryAction","REGENERATE_INSTALLATION_COMMAND"),body.getData());
        assertEquals("reinstallation distribution changed; issue a new command",exception.getMessage());
    }
    @Test void changedLocalSelectionHasEnglishRecoveryWithTheSameStatusAndAction() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        LocaleContextHolder.setLocale(java.util.Locale.US);
        var response=new RuntimeControlExceptionHandler().enrollmentSelectionChanged(new RuntimeInstanceService.EnrollmentSelectionChanged("private diagnostic"));
        var body=(Result<?>) response.getBody();
        assertEquals(409,response.getStatusCode().value());assertNotNull(body);
        assertTrue(body.getMessage().contains("switching installation directories"));
        assertTrue(body.getMessage().contains("Registration has not been exchanged"));
        assertFalse(body.getMessage().contains("private diagnostic"));
        assertEquals(java.util.Map.of("recoveryAction","REGENERATE_INSTALLATION_COMMAND"),body.getData());
    }
}
