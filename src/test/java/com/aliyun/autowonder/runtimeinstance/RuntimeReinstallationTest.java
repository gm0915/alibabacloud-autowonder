package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;

class RuntimeReinstallationTest {
    final RuntimeInstanceDao dao=mock(RuntimeInstanceDao.class);
    final RuntimeCredentialService credentials=new RuntimeCredentialService(Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"),ZoneOffset.UTC));
    final SecretCrypto keys=mock(SecretCrypto.class);
    final RuntimeInstanceService service=new RuntimeInstanceService(dao,mock(ExecutorDao.class),credentials,keys,mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),mock(PresenceManager.class),mock(RuntimeReleaseController.class));
    final RuntimeReinstallationReconciler reconciler=mock(RuntimeReinstallationReconciler.class);
    final RuntimeInstanceDO row=new RuntimeInstanceDO();
    final RuntimeInstanceService.AuthenticatedPrincipal actor=new RuntimeInstanceService.AuthenticatedPrincipal(7,42);
    RuntimeCredentialService.State original;
    String oldManager;
    RuntimeReleaseController.SignedManifest manifest=new RuntimeReleaseController.SignedManifest(1,"0.4.3","darwin","arm64","/api/runtime-artifacts/file","a".repeat(64),"manager",1,"key",List.of(),"signature");
    @BeforeEach void prepare() throws Exception {
        original=credentials.exchanged(credentials.create());
        row.setId(21L);row.setTenantId(7L);row.setWorkspaceAuthorization("42");row.setInstallationId("old-installation");row.setDisplayName("Keep me");
        row.setManagerEpoch(9L);row.setDesiredRevision(4L);row.setObservedRevision(4L);row.setCommitRevision(2L);row.setAdmissionState("OPEN");row.setLifecycleState("READY");
        row.setBootstrapManifest(new ObjectMapper().writeValueAsString(manifest));
        row.setCredentialRef(new ObjectMapper().writeValueAsString(new RuntimeInstanceService.Credentials(original,"old-request")));
        when(keys.encrypt(anyString())).thenAnswer(a->a.getArgument(0));when(keys.decrypt(anyString())).thenAnswer(a->a.getArgument(0));
        when(dao.findById(7L,21L)).thenReturn(row);when(dao.lockById(7L,21L)).thenReturn(row);when(dao.updateState(eq(row),anyLong(),anyLong())).thenReturn(1);
        oldManager=credentials.issue(original,7,21,42,RuntimeCredentialService.Scope.MANAGER);service.setReinstallationReconciler(reconciler);
        doAnswer(a->{row.setInstallationId(a.getArgument(1));row.setManagerEpoch(10L);row.setDesiredRevision(5L);row.setCommitRevision(0L);row.setObservedRevision(0L);return null;}).when(reconciler).replaceIdleInstallation(eq(row),anyString());
    }
    RuntimeInstanceService.InstanceRegistration ticket(String request) {return service.prepareReinstallation(actor,21,request,"darwin");}
    @Test void switchingLocalSigningContextRequiresFreshCommandAndPreservesCurrentInstallation() {
        var first = ticket("first-root");
        var firstAuth = service.authenticateInitial(first.registrationCredential());
        var selected = new RuntimeReleaseController.SignedManifest(1,"0.4.6","darwin","arm64","/api/runtime-artifacts/file","a".repeat(64),"manager",1,"local-install-v1",List.of(),"first-local-signature");
        var resigned = new RuntimeReleaseController.SignedManifest(selected.schema(),selected.releaseKey(),selected.os(),selected.arch(),selected.artifactURL(),selected.digest(),selected.entrypoint(),selected.bootstrapABI(),selected.keyId(),selected.components(),"second-local-signature");
        service.freezeEnrollmentManifest(firstAuth,selected);
        String frozen=row.getBootstrapManifest();
        var failure=assertThrows(RuntimeInstanceService.EnrollmentSelectionChanged.class,()->service.freezeEnrollmentManifest(firstAuth,resigned));
        assertEquals("reinstallation distribution changed; issue a new command",failure.getMessage());
        assertEquals(frozen,row.getBootstrapManifest());
        assertEquals("old-installation",row.getInstallationId());
        assertDoesNotThrow(()->service.authenticate(oldManager));
        var fresh=ticket("new-root");
        assertDoesNotThrow(()->service.freezeEnrollmentManifest(service.authenticateInitial(fresh.registrationCredential()),resigned));
        assertEquals("old-installation",row.getInstallationId());
        verifyNoInteractions(reconciler);
    }
    @Test void issuingAndRegeneratingCommandsNeverRevokesTheCurrentManagerOrChangesTheInstance() {
        var first=ticket("first");assertEquals(21,first.runtimeInstanceId().value());assertNotEquals("old-installation",first.installationId());
        assertEquals("old-installation",row.getInstallationId());assertEquals("READY",row.getLifecycleState());
        assertEquals(RuntimeCredentialService.Scope.MANAGER,service.authenticate(oldManager).scope());
        assertEquals(first.registrationCredential(),ticket("first").registrationCredential());
        assertThrows(SecurityException.class,()->service.authenticate(first.registrationCredential()));
        ticket("second");assertThrows(SecurityException.class,()->service.authenticateInitial(first.registrationCredential()));
        assertDoesNotThrow(()->service.authenticate(oldManager));verifyNoInteractions(reconciler);
    }
    @Test void successfulExchangeRetainsInstanceAndOnlyThenRevokesTheOldInstallation() {
        var ticket=ticket("replace");var auth=service.authenticateInitial(ticket.registrationCredential());
        assertEquals(ticket.installationId(),service.bootstrapIdentity(auth,"darwin").get("installationId"));
        service.freezeEnrollmentManifest(auth,manifest);assertEquals(manifest,service.manifest(row));
        assertDoesNotThrow(()->service.authenticate(oldManager));
        var installed=service.exchange(auth,"replace","darwin","arm64");
        assertEquals(21,installed.runtimeInstanceId().value());assertEquals(ticket.installationId(),row.getInstallationId());assertEquals("Keep me",row.getDisplayName());
        assertThrows(SecurityException.class,()->service.authenticate(oldManager));assertDoesNotThrow(()->service.authenticate(installed.managerCredential()));
        var replay=service.exchange(service.authenticateInitial(ticket.registrationCredential()),"replace","darwin","arm64");
        assertEquals(installed.managerCredential(),replay.managerCredential());verify(reconciler,times(1)).replaceIdleInstallation(row,ticket.installationId());
    }
    @Test void enrollmentAndArchitectureMustMatchAndCannotReplaceAFrozenPackage() {
        var ticket=ticket("replace");var auth=service.authenticateInitial(ticket.registrationCredential());
        assertThrows(SecurityException.class,()->service.bootstrapIdentity(auth,"linux"));
        assertThrows(IllegalStateException.class,()->service.exchange(auth,"replace","darwin","arm64"));
        service.freezeEnrollmentManifest(auth,manifest);
        assertThrows(SecurityException.class,()->service.exchange(auth,"replace","darwin","amd64"));
        assertThrows(SecurityException.class,()->service.exchange(auth,"other","darwin","arm64"));
        assertDoesNotThrow(()->service.authenticate(oldManager));verifyNoInteractions(reconciler);
    }
    @Test void changedSourceOrDeletedWorkspaceScopeCannotBeTakenOver() {
        var ticket=ticket("replace");row.setManagerEpoch(10L);
        assertThrows(SecurityException.class,()->service.authenticateInitial(ticket.registrationCredential()));
        assertThrows(SecurityException.class,()->service.prepareReinstallation(new RuntimeInstanceService.AuthenticatedPrincipal(7,99),21,"other","darwin"));
        row.setLifecycleState("DELETED");assertThrows(SecurityException.class,()->ticket("deleted"));
    }
    @Test void unfinishedExecutionRejectionLeavesTheOriginalCredentialsAvailable() {
        var ticket=ticket("replace");var auth=service.authenticateInitial(ticket.registrationCredential());service.freezeEnrollmentManifest(auth,manifest);
        doThrow(new IllegalStateException("busy")).when(reconciler).replaceIdleInstallation(eq(row),anyString());
        assertThrows(IllegalStateException.class,()->service.exchange(auth,"replace","darwin","arm64"));assertDoesNotThrow(()->service.authenticate(oldManager));assertEquals("old-installation",row.getInstallationId());
    }
}
