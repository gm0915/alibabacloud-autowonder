package com.aliyun.autowonder.workitem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 有界后台扫描：重放已提交事实，并按增量游标检测新进入 STUCK 的工单。
 * 定时任务 Run 与独立会话不在此路径内，保持各自既有机制。
 */
@Component
public class WorkitemExecutionAlertScanTask {

    private static final Logger log = LoggerFactory.getLogger(WorkitemExecutionAlertScanTask.class);

    private final WorkitemExecutionAlertService alertService;

    @Value("${autowonder.workitem.execution-alert.enabled:false}")
    private boolean enabled = false;
    @Value("${autowonder.workitem.execution-alert.batch-size:100}")
    private int batchSize = 100;

    public WorkitemExecutionAlertScanTask(WorkitemExecutionAlertService alertService) {
        this.alertService = alertService;
    }

    @Scheduled(fixedDelayString = "${autowonder.workitem.execution-alert.scan-interval-ms:30000}",
            initialDelayString = "${autowonder.workitem.execution-alert.initial-delay-ms:60000}")
    public void run() {
        if (!enabled || batchSize <= 0) {
            return;
        }
        try {
            alertService.processPendingFacts(batchSize);
        } catch (Exception e) {
            log.error("workitem execution alert fact sweep failed", e);
        }
        try {
            alertService.scan(batchSize, System.currentTimeMillis());
        } catch (Exception e) {
            log.error("workitem execution alert scan failed", e);
        }
    }

    // Test seams: properties are normally injected by Spring.
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }
}