package com.aliyun.autowonder.websocket;
import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ManagedAdmissionCoordinatorTest {
    @Test void preparedAttestationReconfirmsViaRequestedCommandOnCurrentSession() throws Exception {
        var executors=mock(ExecutorDao.class);
        var ownership=mock(ExecutionOwnershipService.class);
        var presence=mock(PresenceManager.class);
        var redis=mock(RedisManager.class);
        var coordinator=new ManagedAdmissionCoordinator(executors, ownership, mock(SessionRegistry.class), presence, redis);
        var binding=new ExecutorDO();
        binding.setTenantId(7L); binding.setManagementMode("managed"); binding.setRuntimeInstanceId(10L);
        binding.setWorkerGeneration(3L);
        when(executors.findById(20L)).thenReturn(binding);
        when(presence.currentSessionId(20L)).thenReturn("new-session");
        var unit = new ExecutionOwnershipService.WorkerUnit("unit","invocation","boot","birth","group",null);
        var prepared = new ExecutionOwnershipService.Preparation("same-request", null, null, null,
                "2027-01-01T00:00:00Z","PREPARED",unit,null,null);
        when(ownership.prepare(any(),isNull(),eq(42L),eq(1))).thenReturn(prepared);
        // A send alone never grants admission, even when the database already has an attestation.
        assertThrows(ManagedAdmissionCoordinator.Deferred.class, () -> coordinator.prepare(7,20,null,42L,1));
        var frame=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(redis).publish(eq(WsDispatchTransport.BROADCAST_CHANNEL),frame.capture());
        var wire = new com.fasterxml.jackson.databind.ObjectMapper().readTree(frame.getValue());
        assertEquals("new-session",wire.path("sessionId").asText());
        var command=wire.get("preparation");
        assertEquals("REQUESTED",command.path("state").asText());
        assertEquals(prepared.requestId(),command.path("requestId").asText());
        assertEquals(prepared.expiresAt(),command.path("expiresAt").asText());
        assertFalse(command.has("unit"));
        assertFalse(command.has("budget"));
        assertFalse(command.has("scope"));
        assertEquals("PREPARED", prepared.state());
    }

    @Test void legacyDoesNotRequestManagedReservationAndDisconnectedManagedStaysDeferred() {
        var executors=mock(ExecutorDao.class); var ownership=mock(ExecutionOwnershipService.class);
        var sessions=mock(SessionRegistry.class); var presence=mock(PresenceManager.class); var redis=mock(RedisManager.class);
        var coordinator=new ManagedAdmissionCoordinator(executors,ownership,sessions,presence,redis);
        var binding=new ExecutorDO(); binding.setId(20L); binding.setTenantId(7L); binding.setAgentId(9L);
        when(executors.findById(20L)).thenReturn(binding);
        var dispatch=new DispatchDO(); dispatch.setId(30L); dispatch.setTenantId(7L); dispatch.setExecutorId(20L); dispatch.setAttempt(1);
        assertNull(coordinator.prepare(dispatch)); verifyNoInteractions(ownership);
        binding.setManagementMode("managed"); binding.setRuntimeInstanceId(10L); binding.setWorkerGeneration(3L);
        assertThrows(ManagedAdmissionCoordinator.Deferred.class,()->coordinator.prepare(dispatch));
        verifyNoInteractions(ownership);
    }
}
