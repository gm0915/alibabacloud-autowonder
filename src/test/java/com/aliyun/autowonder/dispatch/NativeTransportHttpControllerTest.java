package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.NativeTransportProtocol.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import java.util.Set;

class NativeTransportHttpControllerTest {
    @Test void actualPrivateRoutesRequireWorkerAuthAndRetainMachineHttpFailures() throws Exception {
        var dao=mock(ExecutorDao.class);var tokens=mock(TokenService.class);var spaces=mock(WorkspaceDao.class);
        var row=new ExecutorDO();row.setId(20L);row.setTenantId(7L);row.setRuntimeInstanceId(10L);row.setWorkerGeneration(3L);row.setManagementMode("managed");row.setTokenRef("encrypted");
        when(dao.findById(20L)).thenReturn(row);when(tokens.validate("encrypted","worker")).thenReturn(true);when(spaces.countUsable(7L)).thenReturn(1L);
        var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
        var service=mock(NativeTransportService.class);
        when(service.admit(any(),any())).thenThrow(new SecurityException("invalid native transport identity"));
        when(service.renew(any(),any())).thenThrow(new ManagedCompatibilityGate.Unavailable("disabled"));
        var mvc=MockMvcBuilders.standaloneSetup(new NativeTransportHttpController(service)).setControllerAdvice(new RuntimeControlExceptionHandler())
                .addFilter(new ExecutionWorkerAuthFilter(dao,tokens,spaces,gate)).build();
        String root=ExecutionWorkerAuthFilter.ROOT+"/native-transport/";
        mvc.perform(post(root+"admit").contentType("application/json").content("{}")) .andExpect(status().isUnauthorized());
        mvc.perform(post(root+"admit").header("Authorization","Bearer worker").header("X-Executor-Id","20").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(root+"renew").header("Authorization","Bearer worker").header("X-Executor-Id","20").contentType("application/json").content("{}"))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post(root+"renew").header("Authorization","Bearer worker").header("X-Executor-Id","20").contentType("application/json").content(new byte[16385]))
                .andExpect(status().isPayloadTooLarge());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var ref=json.treeToValue(json.readTree(getClass().getResourceAsStream("/native-transport/v1.json")).path("claims").path("nativeLifetimeRef"),NativeLifetimeRef.class);
        var permit=new ManagedExecutionGrant(new byte[32],java.time.Clock.systemUTC()).issueNativeTransport(ref);
        doReturn(permit).when(service).renew(any(),any());
        mvc.perform(post(root+"renew").header("Authorization","Bearer worker").header("X-Executor-Id","20").contentType("application/json").content(json.writeValueAsBytes(new RenewRequest(ref,permit.identitySeal()))))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.schema").value(NativeTransportProtocol.SCHEMA)).andExpect(jsonPath("$.purpose").value(NativeTransportProtocol.PURPOSE))
                .andExpect(jsonPath("$.nativeLifetimeRef.executorId").value("20")).andExpect(jsonPath("$.grant").doesNotExist());
        for(String bad:new String[]{"renew/","verify","admit/extra"}) mvc.perform(post(root+bad)).andExpect(status().isNotFound());
        mvc.perform(get(root+"renew")).andExpect(status().isNotFound());
        for(String token:new String[]{"awnt1.fake.fake","manager","mcp-jwt"}) mvc.perform(post(root+"renew").header("Authorization","Bearer "+token).header("X-Executor-Id","20")).andExpect(status().isUnauthorized());
    }
}
