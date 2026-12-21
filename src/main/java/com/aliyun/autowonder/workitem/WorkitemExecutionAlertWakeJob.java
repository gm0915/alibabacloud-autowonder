package com.aliyun.autowonder.workitem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 提交后异步唤醒事实消费，避免派发 ACK 等待告警处理；突发多条事实合并为一轮消费。
 * 进程退出前由 {@link #destroy()} 收敛线程。
 */
@Component
public class WorkitemExecutionAlertWakeJob implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(WorkitemExecutionAlertWakeJob.class);

    private final WorkitemExecutionAlertService alertService;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "workitem-execution-alert");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean pending = new AtomicBoolean();

    @Value("${autowonder.workitem.execution-alert.batch-size:100}")
    private int batchSize = 100;

    public WorkitemExecutionAlertWakeJob(WorkitemExecutionAlertService alertService) {
        this.alertService = alertService;
    }

    public void wake() {
        if (!pending.compareAndSet(false, true)) {
            return;
        }
        executor.submit(() -> {
            pending.set(false);
            try {
                alertService.processPendingFacts(batchSize);
            } catch (Exception e) {
                log.error("workitem execution alert post-commit consumption failed", e);
            }
        });
    }

    // Test seam: property is normally injected by Spring.
    void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    @Override
    public void destroy() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}