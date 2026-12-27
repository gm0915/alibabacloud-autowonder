package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.websocket.ConversationRealtimePublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Map;
import java.util.concurrent.*;

/** Invalidate observations only after their authoritative database commit. */
@Component
public class RuntimeStatusRealtimePublisher {
    private final ConversationRealtimePublisher publisher;
    private final Executor executor;
    @org.springframework.beans.factory.annotation.Autowired
    public RuntimeStatusRealtimePublisher(ConversationRealtimePublisher publisher) {
        this(publisher,new ThreadPoolExecutor(0,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64),task->{
            Thread thread=new Thread(task,"runtime-status-notification");thread.setDaemon(true);return thread;
        },new ThreadPoolExecutor.DiscardPolicy()));
    }
    RuntimeStatusRealtimePublisher(ConversationRealtimePublisher publisher,Executor executor) { this.publisher=publisher;this.executor=executor; }
    @javax.annotation.PreDestroy public void close() { if(executor instanceof ExecutorService service) service.shutdownNow(); }
    public void changed(RuntimeInstanceDO row) {
        String workspace=row.getWorkspaceAuthorization();
        if(workspace==null || !workspace.matches("[1-9][0-9]{0,18}") || row.getId()==null) return;
        String channel="runtimes:"+workspace;
        var payload=Map.of("runtimeInstanceId",row.getId().toString());
        Runnable send=()->executor.execute(()->publisher.publish(channel,"runtime.status.changed",payload));
        if(TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { send.run(); }
            });
        } else send.run();
    }
}
