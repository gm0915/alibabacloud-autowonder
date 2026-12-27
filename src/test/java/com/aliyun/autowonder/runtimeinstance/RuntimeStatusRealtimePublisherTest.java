package com.aliyun.autowonder.runtimeinstance;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import com.aliyun.autowonder.websocket.ConversationRealtimePublisher;
import java.util.Map;

class RuntimeStatusRealtimePublisherTest {
    @Test void onlyPublishesAnInvalidationAfterCommitAndNeverCredentials() {
        var bus=mock(ConversationRealtimePublisher.class);
        var publisher=new RuntimeStatusRealtimePublisher(bus,Runnable::run);
        var row=new RuntimeInstanceDO();row.setId(9L);row.setWorkspaceAuthorization("1");row.setCredentialRef("secret-token");
        TransactionSynchronizationManager.initSynchronization();
        try {
            publisher.changed(row);verifyNoInteractions(bus);
            var callbacks=TransactionSynchronizationManager.getSynchronizations();assertEquals(1,callbacks.size());
            callbacks.getFirst().afterCommit();
            verify(bus).publish("runtimes:1","runtime.status.changed",Map.of("runtimeInstanceId","9"));
        } finally { TransactionSynchronizationManager.clearSynchronization();publisher.close(); }
    }
    @Test void rollbackDoesNotPublish() {
        var bus=mock(ConversationRealtimePublisher.class);var publisher=new RuntimeStatusRealtimePublisher(bus,Runnable::run);
        var row=new RuntimeInstanceDO();row.setId(9L);row.setWorkspaceAuthorization("1");
        TransactionSynchronizationManager.initSynchronization();
        try { publisher.changed(row);TransactionSynchronizationManager.getSynchronizations().forEach(s->s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));verifyNoInteractions(bus); }
        finally { TransactionSynchronizationManager.clearSynchronization();publisher.close(); }
    }
}
