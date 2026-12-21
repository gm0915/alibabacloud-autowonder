package com.aliyun.autowonder.approval;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class ChiefHttpAsyncConfiguration implements WebMvcConfigurer {
    static String[] responseContextPaths() {
        return new String[] {"/api/workitem-approval/classify", "/api/discussions/*/chief",
                "/api/discussions/*/messages/*/agents/*/reply"};
    }

    static ThreadPoolTaskExecutor newExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("chief-http-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }

    @Bean
    public ChiefHttpRequests chiefHttpRequests() {
        // This pool is owned by Chief requests; Boot retains its existing MVC executor bean.
        ThreadPoolTaskExecutor executor = newExecutor();
        executor.initialize();
        return new ChiefHttpRequests(executor, executor::shutdown);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ChiefHttpRequests.ResponseContextInterceptor())
                .addPathPatterns(responseContextPaths());
    }
}
