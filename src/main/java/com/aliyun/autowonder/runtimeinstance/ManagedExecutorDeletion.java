package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorService;
import org.springframework.stereotype.Service;

import java.util.Objects;

@Service
public class ManagedExecutorDeletion {
    private final ExecutorDao executors;
    private final ProviderBindingPolicy providers;
    private final ExecutorService executorService;
    private QcaBindingService qca;

    public ManagedExecutorDeletion(ExecutorDao executors, ProviderBindingPolicy providers, ExecutorService executorService) {
        this.executors = executors; this.providers = providers; this.executorService = executorService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setQcaBindings(QcaBindingService value) { qca = value; }

    public void delete(long id, long tenantId, long userId) {
        executorService.delete(id, tenantId, userId);
    }
}
