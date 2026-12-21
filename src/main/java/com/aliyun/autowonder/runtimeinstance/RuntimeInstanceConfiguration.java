package com.aliyun.autowonder.runtimeinstance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

import java.util.*;

import javax.sql.DataSource;

@Configuration
public class RuntimeInstanceConfiguration {
    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<RuntimeMachineAuthFilter>
            runtimeMachineAuthRegistration(
                    RuntimeInstanceService service,
                    com.aliyun.autowonder.workspace.WorkspaceDao workspaces) {
        var registration =
                new org.springframework.boot.web.servlet.FilterRegistrationBean<
                        RuntimeMachineAuthFilter>();
        registration.setFilter(new RuntimeMachineAuthFilter(service, workspaces));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(0);
        return registration;
    }

    @Bean
    public org.springframework.boot.web.servlet.FilterRegistrationBean<com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter>
            executionWorkerAuthRegistration(com.aliyun.autowonder.executor.ExecutorDao executors,
                    com.aliyun.autowonder.executor.TokenService tokens,
                    com.aliyun.autowonder.workspace.WorkspaceDao workspaces, ManagedCompatibilityGate gate) {
        var registration = new org.springframework.boot.web.servlet.FilterRegistrationBean<com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter>();
        registration.setFilter(new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter(executors,tokens,workspaces,gate));
        registration.addUrlPatterns("/api/*"); registration.setOrder(0); return registration;
    }
    @Bean
    public ManagedCompatibilityGate managedCompatibilityGate(
            DataSource source,
            @Value("${autowonder.runtime.managed-enabled:true}") boolean enabled,
            @Value("${autowonder.runtime.managed-protocols:v1}") String protocols) {
        // Freeze capability at candidate startup. Legacy never requires the added schema.
        boolean ready = new ManagedSchemaCapability().detect(source);
        return new ManagedCompatibilityGate(
                enabled, () -> ready, Set.copyOf(Arrays.asList(protocols.split(","))));
    }
}
