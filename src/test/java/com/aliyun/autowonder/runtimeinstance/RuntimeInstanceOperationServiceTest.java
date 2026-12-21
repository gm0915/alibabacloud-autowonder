package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import java.util.Map;

import org.junit.jupiter.api.Test;
import java.util.List;

class RuntimeInstanceOperationServiceTest {
    @Test
    void operationTargetsCannotBeImplicitOrMutable() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new RuntimeInstanceOperationService.OperationRequest(
                                "", "UPGRADE", "x", "a".repeat(64)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new RuntimeInstanceOperationService.OperationRequest(
                                "r", "UPGRADE", "x", "bad"));
    }

    @Test
    void automaticManagedUpgradeUsesTheAcceptedReleaseAndNeverDowngrades() {
        var instances = mock(RuntimeInstanceDao.class);
        var operations = mock(RuntimeInstanceOperationDao.class);
        var control = mock(RuntimeInstanceService.class);
        var releases = mock(RuntimeReleaseController.class);
        var service = spy(new RuntimeInstanceOperationService(instances, operations, control, releases));

        var binding = new com.aliyun.autowonder.executor.ExecutorDO();
        binding.setTenantId(7L);
        binding.setRuntimeInstanceId(21L);
        binding.setManagementMode("managed");
        var instance = new RuntimeInstanceDO();
        instance.setTenantId(7L);
        instance.setId(21L);
        instance.setWorkspaceAuthorization("42");
        instance.setCommitRevision(4L);
        instance.setObservedRelease("0.3.58");
        when(instances.lockById(7L, 21L)).thenReturn(instance);

        String digest = "a".repeat(64);
        var committed = new RuntimeInstanceOperationDO();
        committed.setRequestId("original-release");
        committed.setTargetRelease("0.3.64");
        committed.setTargetDigest(digest);
        committed.setReceipt("""
                {"receipt":{"txId":"original-release","targetDigest":"%s","commitRevision":"4",
                "actualBootRecord":{"revision":"4","active":"%s",
                "pending":{"txId":"original-release","phase":"COMMITTED"}}}}
                """.formatted(digest, digest));
        when(operations.findLatestCommittedUpgrade(7L, 21L)).thenReturn(committed);
        when(control.manifest(instance)).thenReturn(manifest("0.3.58", "b"));
        when(releases.recommendedVersion()).thenReturn("0.3.62", "0.3.64", "opaque", "0.3.65");
        when(releases.byRelease("0.3.65", "darwin", "arm64")).thenReturn(manifest("0.3.65", "c"));
        when(releases.recommended("darwin", "arm64")).thenReturn(manifest("0.3.62", "b"));
        var queued = new RuntimeInstanceOperationDO();
        queued.setPhase("REQUESTED");
        doReturn(queued).when(service).requestOperation(any(), any(), eq("darwin"), eq("arm64"));

        assertNull(service.requestAutomaticUpgradeForBinding(binding));
        assertNull(service.requestAutomaticUpgradeForBinding(binding));
        verify(service, never()).requestOperation(any(), any(), anyString(), anyString());

        assertNull(service.requestAutomaticUpgradeForBinding(binding));
        verify(service, never()).requestOperation(any(), any(), anyString(), anyString());
        assertEquals("REQUESTED", service.requestAutomaticUpgradeForBinding(binding).getStatus());
        verify(service).requestOperation(any(), argThat(r -> "0.3.65".equals(r.targetRelease())),
                eq("darwin"), eq("arm64"));
        assertEquals("REQUESTED", service.requestUpgradeForBinding(binding, null).getStatus());
        verify(service).requestOperation(any(), argThat(r -> "0.3.62".equals(r.targetRelease())),
                eq("darwin"), eq("arm64"));
    }

    @Test
    void firstAutomaticUpgradeRequiresAnObservedVersionBehindTheManagedRecommendation() {
        var instances = mock(RuntimeInstanceDao.class);
        var operations = mock(RuntimeInstanceOperationDao.class);
        var control = mock(RuntimeInstanceService.class);
        var releases = mock(RuntimeReleaseController.class);
        var service = spy(new RuntimeInstanceOperationService(instances, operations, control, releases));
        var binding = new com.aliyun.autowonder.executor.ExecutorDO();
        binding.setManagementMode("managed");
        binding.setTenantId(7L);
        binding.setRuntimeInstanceId(21L);
        var instance = new RuntimeInstanceDO();
        instance.setTenantId(7L);
        instance.setId(21L);
        instance.setWorkspaceAuthorization("42");
        instance.setCommitRevision(0L);
        when(instances.lockById(7L, 21L)).thenReturn(instance);
        when(releases.recommendedVersion()).thenReturn("0.4.0");
        for (String installed : java.util.Arrays.asList(null, "unknown", "0.4.0", "0.4.1")) {
            instance.setObservedRelease(installed);
            assertNull(service.requestAutomaticUpgradeForBinding(binding));
        }
        verify(releases, never()).byRelease(anyString(), anyString(), anyString());
        instance.setObservedRelease("0.3.99");
        when(control.manifest(instance)).thenReturn(manifest("0.3.99", "a"));
        when(releases.byRelease("0.4.0", "darwin", "arm64")).thenReturn(manifest("0.4.0", "b"));
        var queued = new RuntimeInstanceOperationDO();
        queued.setPhase("REQUESTED");
        doReturn(queued).when(service).requestOperation(any(), any(), eq("darwin"), eq("arm64"));
        assertEquals("REQUESTED", service.requestAutomaticUpgradeForBinding(binding).getStatus());
        verify(service).requestOperation(any(), argThat(r -> "0.4.0".equals(r.targetRelease())
                && "b".repeat(64).equals(r.targetDigest())), eq("darwin"), eq("arm64"));
    }

    private static RuntimeReleaseController.SignedManifest manifest(String version, String digestPrefix) {
        return new RuntimeReleaseController.SignedManifest(
                1, version, "darwin", "arm64", "", digestPrefix.repeat(64), "", 1, "", List.of(), "");
    }

    @Test void firstLocalPackageOperationUsesFrozenManifestWithoutRegistryLookup() throws Exception {
        var instances=mock(RuntimeInstanceDao.class);var operations=mock(RuntimeInstanceOperationDao.class);
        var control=mock(RuntimeInstanceService.class);var releases=mock(RuntimeReleaseController.class);
        var service=new RuntimeInstanceOperationService(instances,operations,control,releases);
        var auth=new RuntimeCredentialService.InstanceAuth(7,21,42,RuntimeCredentialService.Scope.MANAGER);
        var row=new RuntimeInstanceDO();row.setId(21L);row.setTenantId(7L);row.setManagerEpoch(1L);row.setDesiredRevision(0L);row.setCommitRevision(0L);
        var local=new RuntimeReleaseController.SignedManifest(1,"0.4.3-beta.0","darwin","arm64","/api/runtime-artifacts/darwin/arm64/0.4.3-beta.0","a".repeat(64),"autowonder-manager",1,"local-install-v1",List.of(new RuntimeReleaseController.ComponentDigest("autowonder-manager","b".repeat(64))),java.util.Base64.getEncoder().encodeToString(new byte[64]));
        row.setDesiredRelease(local.releaseKey());
        when(control.require(auth,true)).thenReturn(row);when(control.manifest(row)).thenReturn(local);
        when(control.desiredSnapshot(auth,0,null)).thenReturn(new DesiredSnapshot(Decimal.of(0),List.of(),List.of(),null));
        when(control.deploymentInventory(auth)).thenReturn(List.of());
        when(releases.exact(anyString(),anyString(),anyString(),anyString())).thenThrow(new IllegalArgumentException("release not authorized"));
        doAnswer(call->{((RuntimeInstanceOperationDO)call.getArgument(0)).setId(101L);return null;}).when(operations).insert(any());
        when(instances.compareAndSetActiveOperation(7L,21L,1L,null,101L)).thenReturn(1);
        var result=service.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("first-local","UPGRADE",local.releaseKey(),local.digest()),"darwin","arm64");
        assertEquals("REQUESTED",result.getPhase());
        assertEquals(local.releaseKey(),result.getTargetRelease());
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(local),new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getFrozenInventory()).path("manifest"));
        verifyNoInteractions(releases);
        row.setCommitRevision(2L);
        assertThrows(IllegalArgumentException.class,()->service.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("later-local","UPGRADE",local.releaseKey(),local.digest()),"darwin","arm64"));
        verify(releases).exact(local.releaseKey(),local.digest(),"darwin","arm64");
        row.setCommitRevision(0L);
        assertThrows(IllegalArgumentException.class,()->service.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("other-target","UPGRADE","0.4.9","c".repeat(64)),"darwin","arm64"));
        verify(releases).exact("0.4.9","c".repeat(64),"darwin","arm64");
    }

    @Test void explicitVerifiedPackageKeepsNormalUpgradeAndChecksSourceUnderTheInstanceLock() throws Exception {
        var instances = mock(RuntimeInstanceDao.class); var operations = mock(RuntimeInstanceOperationDao.class);
        var control = mock(RuntimeInstanceService.class); var releases = mock(RuntimeReleaseController.class);
        var service = new RuntimeInstanceOperationService(instances, operations, control, releases);
        var actor = new RuntimeInstanceService.AuthenticatedPrincipal(7L, 42L);
        var auth = new RuntimeCredentialService.InstanceAuth(7L, 21L, 42L, RuntimeCredentialService.Scope.MANAGER);
        var row = new RuntimeInstanceDO(); row.setId(21L); row.setTenantId(7L); row.setInstallationId("original-installation");
        row.setManagerEpoch(1L); row.setDesiredRevision(4L); row.setCommitRevision(3L); row.setObservedRelease("0.4.3");
        var initial = manifest("0.4.3", "a");
        var target = new RuntimeReleaseController.SignedManifest(1, "0.4.3-local.7.21." + "d".repeat(64), "darwin", "arm64",
                "/api/runtime-artifacts/darwin/arm64/0.4.3-local.7.21." + "d".repeat(64), "b".repeat(64), "runtime", 1,
                "npm-integrity-v1", List.of(new RuntimeReleaseController.ComponentDigest("runtime", "c".repeat(64))), null);
        when(control.require(auth, true)).thenReturn(row); when(control.manifest(row)).thenReturn(initial);
        when(control.desiredSnapshot(auth, 4L, null)).thenReturn(new DesiredSnapshot(Decimal.of(4L), List.of(), List.of(), null));
        when(control.deploymentInventory(auth)).thenReturn(List.of());
        doAnswer(call -> { call.<RuntimeInstanceOperationDO>getArgument(0).setId(101L); return null; }).when(operations).insert(any());
        when(instances.compareAndSetActiveOperation(7L, 21L, 1L, null, 101L)).thenReturn(1);
        var evidence = Map.<String, Object>of("kind", "ADMIN_SELECTED_NPM_ARCHIVE_V1", "packageSha256", "e".repeat(64));
        var selected = new RuntimeLocalPackageUpgradeService.Verified(7L, 21L,
                RuntimeLocalPackageUpgradeService.fingerprint(row), target, evidence);

        var result = service.requestLocalPackageUpgrade(actor, 21L, "verified-package", selected);

        assertEquals("REQUESTED", result.getPhase()); assertEquals("UPGRADE", result.getOperationType());
        assertEquals(target.digest(), result.getTargetDigest());
        assertEquals("original-installation", row.getInstallationId());
        assertEquals(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(evidence),
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getFrozenInventory()).path("localPackage"));
        verifyNoInteractions(releases);
        row.setManagerEpoch(2L);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> service.requestLocalPackageUpgrade(actor, 21L, "changed-source", selected));
        assertThrows(SecurityException.class, () -> service.requestLocalPackageUpgrade(actor, 22L, "foreign", selected));
        verify(operations, times(1)).insert(any());
    }
    @Test void stopUsesTheCurrentCommittedManifestWithoutRegistryLookup() throws Exception {
        var instances=mock(RuntimeInstanceDao.class);var operations=mock(RuntimeInstanceOperationDao.class);
        var control=mock(RuntimeInstanceService.class);var releases=mock(RuntimeReleaseController.class);
        var service=new RuntimeInstanceOperationService(instances,operations,control,releases);
        var auth=new RuntimeCredentialService.InstanceAuth(7,21,42,RuntimeCredentialService.Scope.MANAGER);
        var row=new RuntimeInstanceDO();row.setId(21L);row.setTenantId(7L);row.setManagerEpoch(1L);row.setDesiredRevision(2L);row.setCommitRevision(4L);row.setObservedRelease("0.4.3-beta.1");
        var local=new RuntimeReleaseController.SignedManifest(1,"0.4.3-beta.1","linux","arm64","/api/runtime-artifacts/linux/arm64/0.4.3-beta.1","a".repeat(64),"autowonder-manager",1,"local-install-v1",List.of(),"signed-original");
        var original=manifest("0.4.2","b");
        var committed=new RuntimeInstanceOperationDO();committed.setTenantId(7L);committed.setRuntimeInstanceId(21L);committed.setOperationType("UPGRADE");committed.setRequestId("installed");committed.setPhase("COMMITTED");committed.setTargetRelease(local.releaseKey());committed.setTargetDigest(local.digest());
        var json=new com.fasterxml.jackson.databind.ObjectMapper();committed.setFrozenInventory(json.writeValueAsString(Map.of("manifest",local)));
        committed.setReceipt("{\"receipt\":{\"txId\":\"installed\",\"targetDigest\":\""+local.digest()+"\",\"commitRevision\":\"4\",\"actualBootRecord\":{\"revision\":\"4\",\"active\":\""+local.digest()+"\",\"pending\":{\"txId\":\"installed\",\"phase\":\"COMMITTED\"}}}}");
        when(control.require(auth,true)).thenReturn(row);when(control.manifest(row)).thenReturn(original);
        when(operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(committed);
        when(control.desiredSnapshot(auth,2,null)).thenReturn(new DesiredSnapshot(Decimal.of(2),List.of(),List.of(),null));when(control.deploymentInventory(auth)).thenReturn(List.of());
        doAnswer(call->{((RuntimeInstanceOperationDO)call.getArgument(0)).setId(101L);return null;}).when(operations).insert(any());when(instances.compareAndSetActiveOperation(7L,21L,1L,null,101L)).thenReturn(1);
        var request=assertDoesNotThrow(()->new RuntimeInstanceOperationService.OperationRequest("stop-installed","STOP",null,null));
        var stopped=service.requestOperation(auth,request,"linux","arm64");
        assertEquals(local.digest(),stopped.getTargetDigest());assertEquals(local.releaseKey(),stopped.getTargetRelease());
        assertEquals(json.valueToTree(local),json.readTree(stopped.getFrozenInventory()).path("manifest"));
        verifyNoInteractions(releases);
        row.setActiveOperationId(null);
        assertThrows(IllegalArgumentException.class,()->service.requestOperation(auth,new RuntimeInstanceOperationService.OperationRequest("stop-wrong","STOP","0.4.9","c".repeat(64)),"linux","arm64"));
        verifyNoInteractions(releases);
    }
    @Test void stopCannotAcceptPartialOrMissingUpgradeTargets() {
        assertThrows(IllegalArgumentException.class,()->new RuntimeInstanceOperationService.OperationRequest("partial","STOP","x",null));
        assertThrows(IllegalArgumentException.class,()->new RuntimeInstanceOperationService.OperationRequest("upgrade","UPGRADE",null,null));
    }
    @Test void stopReplayKeepsDurableTargetAfterStopCommitWithoutRegistry() throws Exception {
        var f=new StopFixture();
        var request=new RuntimeInstanceOperationService.OperationRequest("stop","STOP",null,null);
        var op=f.service.requestOperation(f.auth,request,"linux","arm64");
        when(f.operations.findByRequest(7L,21L,"stop")).thenReturn(op);
        f.row.setActiveOperationId(101L);
        assertSame(op,f.service.requestOperation(f.auth,request,"linux","arm64"));
        verify(f.instances,never()).compareAndSetActiveOperation(7L,21L,1L,101L,null);
        op.setPhase("DRAINING");
        when(f.operations.updatePhase(any(),eq(0L),eq("DRAINING"))).thenReturn(1);
        when(f.instances.compareAndSetActiveOperation(7L,21L,1L,101L,null)).thenReturn(1);
        var boot=new BootRecord(Decimal.of(4),f.current.digest(),null,new BootPending("installed",f.current.digest(),"COMMITTED",List.of()),"CLOSED");
        assertEquals("COMMITTED",f.service.confirmStop(f.auth,new RuntimeInstanceOperationService.StopProof("stop",Decimal.of(1),f.current.digest(),boot,List.of())).phase());
        f.row.setActiveOperationId(null);f.row.setCommitRevision(5L);
        when(f.operations.findLatestCommittedUpgrade(7L,21L)).thenThrow(new AssertionError("replay must not resolve current artifact"));
        assertSame(op,f.service.requestOperation(f.auth,request,"linux","arm64"));
        assertSame(op,f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("stop","STOP",f.current.releaseKey(),f.current.digest()),"linux","arm64"));
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("stop","STOP","wrong","c".repeat(64)),"linux","arm64"));
        verifyNoInteractions(f.releases);
    }
    @Test void stopRejectsChangedPlatformStaleEpochActiveOperationAndUnacceptedArtifact() throws Exception {
        var f=new StopFixture();
        var request=new RuntimeInstanceOperationService.OperationRequest("stop","STOP",null,null);
        assertThrows(IllegalArgumentException.class,()->f.service.requestOperation(f.auth,request,"darwin","arm64"));
        assertThrows(IllegalArgumentException.class,()->f.service.requestOperation(f.auth,request,"linux","amd64"));
        assertThrows(IllegalArgumentException.class,()->f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("bad-version","STOP","wrong",f.current.digest()),"linux","arm64"));
        assertThrows(IllegalArgumentException.class,()->f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("bad-digest","STOP",f.current.releaseKey(),"c".repeat(64)),"linux","arm64"));
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("epoch","STOP",null,null,0L),"linux","arm64"));
        f.row.setActiveOperationId(999L);
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        f.row.setActiveOperationId(null);f.row.setCommitRevision(0L);
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        f.row.setCommitRevision(4L);f.committed.setReceipt("{\"receipt\":{\"txId\":\"foreign\"}}");
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        verify(f.operations,never()).insert(any());verifyNoInteractions(f.releases);
    }
    @Test void stopUsesImmutableInstalledEvidenceAfterNonArtifactRevisionChanges() throws Exception {
        var f=new StopFixture();f.row.setCommitRevision(8L);
        var op=f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("stop-later","STOP",null,null),"linux","arm64");
        assertEquals(f.current.digest(),op.getTargetDigest());verifyNoInteractions(f.releases);
    }
    @Test void stopCannotUseUninstalledBootstrapOrMismatchedFrozenManifest() throws Exception {
        var f=new StopFixture();
        when(f.operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(null);
        var request=new RuntimeInstanceOperationService.OperationRequest("stop","STOP",null,null);
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        f.row.setCommitRevision(0L);
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        when(f.operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(f.committed);f.row.setCommitRevision(4L);
        f.committed.setFrozenInventory("{\"manifest\":{\"releaseKey\":\"wrong\",\"digest\":\""+f.current.digest()+"\",\"os\":\"linux\",\"arch\":\"arm64\"}}");
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        verify(f.operations,never()).insert(any());verifyNoInteractions(f.releases);
    }
    @Test void bootstrapFallbackNeedsAnAcceptedCurrentBootAndNoLaterUpgrade() throws Exception {
        var f=new StopFixture();when(f.control.manifest(f.row)).thenReturn(f.current);f.row.setObservedRelease(f.current.releaseKey());f.row.setDesiredRelease(f.current.releaseKey());
        when(f.operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(null);
        var request=new RuntimeInstanceOperationService.OperationRequest("stop-bootstrap","STOP",null,null);
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));
        var stopped=new RuntimeInstanceOperationDO();stopped.setTenantId(7L);stopped.setRuntimeInstanceId(21L);stopped.setOperationType("STOP");stopped.setPhase("COMMITTED");stopped.setRequestId("prior-stop");stopped.setTargetRelease(f.current.releaseKey());stopped.setTargetDigest(f.current.digest());
        var boot=new BootRecord(Decimal.of(4),f.current.digest(),null,null,"CLOSED");
        stopped.setReceipt(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(new RuntimeInstanceOperationService.StopProof("prior-stop",Decimal.of(1),f.current.digest(),boot,List.of())));
        when(f.operations.findLatestCommittedStop(7L,21L)).thenReturn(stopped);
        assertEquals(f.current.digest(),f.service.requestOperation(f.auth,request,"linux","arm64").getTargetDigest());
        when(f.operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(f.committed);f.committed.setReceipt("{}");
        assertThrows(IllegalStateException.class,()->f.service.requestOperation(f.auth,request,"linux","arm64"));verifyNoInteractions(f.releases);
    }
    @Test void stopProofCannotCommitAnotherArtifactAtTheSameBootRevision() throws Exception {
        var f=new StopFixture();var op=f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("stop","STOP",null,null),"linux","arm64");
        op.setPhase("DRAINING");f.row.setActiveOperationId(101L);when(f.operations.findByRequest(7L,21L,"stop")).thenReturn(op);
        when(f.operations.updatePhase(any(),anyLong(),anyString())).thenReturn(1);when(f.instances.compareAndSetActiveOperation(7L,21L,1L,101L,null)).thenReturn(1);
        var boot=new BootRecord(Decimal.of(4),"c".repeat(64),null,null,"CLOSED");
        assertThrows(IllegalStateException.class,()->f.service.confirmStop(f.auth,new RuntimeInstanceOperationService.StopProof("stop",Decimal.of(1),boot.active(),boot,List.of())));
        assertEquals(101L,f.row.getActiveOperationId());verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
        verify(f.instances,never()).compareAndSetActiveOperation(7L,21L,1L,101L,null);
    }
    @Test void stopTargetValidationAndOrdinaryUpgradeStayStrict() throws Exception {
        for(String[] target:new String[][]{{null,"a".repeat(64)},{"", "a".repeat(64)},{"x",""},{"x","BAD"}})
            assertThrows(IllegalArgumentException.class,()->new RuntimeInstanceOperationService.OperationRequest("invalid","STOP",target[0],target[1]));
        var f=new StopFixture();
        when(f.releases.exact(f.current.releaseKey(),f.current.digest(),"linux","arm64")).thenReturn(f.current);
        f.service.requestOperation(f.auth,new RuntimeInstanceOperationService.OperationRequest("upgrade","UPGRADE",f.current.releaseKey(),f.current.digest()),"linux","arm64");
        verify(f.releases).exact(f.current.releaseKey(),f.current.digest(),"linux","arm64");
    }
    private static class StopFixture {
        final RuntimeInstanceDao instances=mock(RuntimeInstanceDao.class);
        final RuntimeInstanceOperationDao operations=mock(RuntimeInstanceOperationDao.class);
        final RuntimeInstanceService control=mock(RuntimeInstanceService.class);
        final RuntimeReleaseController releases=mock(RuntimeReleaseController.class);
        final RuntimeInstanceOperationService service=new RuntimeInstanceOperationService(instances,operations,control,releases);
        final RuntimeCredentialService.InstanceAuth auth=new RuntimeCredentialService.InstanceAuth(7,21,42,RuntimeCredentialService.Scope.MANAGER);
        final RuntimeInstanceDO row=new RuntimeInstanceDO();
        final RuntimeInstanceOperationDO committed=new RuntimeInstanceOperationDO();
        final RuntimeReleaseController.SignedManifest current=new RuntimeReleaseController.SignedManifest(1,"0.4.3-beta.2","linux","arm64","local","a".repeat(64),"autowonder-manager",1,"local-install-v1",List.of(),"original");
        StopFixture() throws Exception {
            row.setId(21L);row.setTenantId(7L);row.setManagerEpoch(1L);row.setCommitRevision(4L);row.setDesiredRevision(2L);row.setObservedRelease("stale-observation");
            committed.setTenantId(7L);committed.setRuntimeInstanceId(21L);committed.setOperationType("UPGRADE");committed.setRequestId("installed");committed.setPhase("COMMITTED");committed.setTargetRelease(current.releaseKey());committed.setTargetDigest(current.digest());
            committed.setFrozenInventory(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("manifest",current)));
            committed.setReceipt("{\"receipt\":{\"txId\":\"installed\",\"targetDigest\":\""+current.digest()+"\",\"commitRevision\":\"4\",\"actualBootRecord\":{\"revision\":\"4\",\"active\":\""+current.digest()+"\",\"pending\":{\"txId\":\"installed\",\"phase\":\"COMMITTED\"}}}}");
            when(control.require(auth,true)).thenReturn(row);when(control.manifest(row)).thenReturn(manifest("bootstrap","b"));
            when(operations.findLatestCommittedUpgrade(7L,21L)).thenReturn(committed);
            when(control.desiredSnapshot(auth,2,null)).thenReturn(new DesiredSnapshot(Decimal.of(2),List.of(),List.of(),null));when(control.deploymentInventory(auth)).thenReturn(List.of());
            doAnswer(a->{((RuntimeInstanceOperationDO)a.getArgument(0)).setId(101L);return null;}).when(operations).insert(any());
            when(instances.compareAndSetActiveOperation(7L,21L,1L,null,101L)).thenReturn(1);
            org.springframework.test.util.ReflectionTestUtils.setField(service,"jdbc",mock(org.springframework.jdbc.core.JdbcTemplate.class));
        }
    }
    @Test void failureWithoutBootFactNeverReleasesOperation() {
        assertThrows(IllegalArgumentException.class, () -> new RuntimeInstanceOperationService.FailureReceipt("tx",1,"BLOCKED","a".repeat(64),null,List.of()));
    }
    @Test void terminalFailureNeedsActualSourceBootAndClosedInventory() {
        var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(7),"a".repeat(64),null,null,"CLOSED");
        var proof=new RuntimeInstanceOperationService.FailureReceipt("tx",1,"FAILED","a".repeat(64),boot,List.of());
        assertTrue(RuntimeInstanceOperationService.preSwitchFailure("STAGING",proof));
        assertFalse(RuntimeInstanceOperationService.preSwitchFailure("VERIFYING",proof));
        assertFalse(RuntimeInstanceOperationService.preSwitchFailure("COMMITTED",proof));
    }

    @Test void previousCommittedPendingIsNotThisFailedCandidate() {
        var oldBoot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(7),"a".repeat(64),null,new ManagedProtocol.BootPending("prior","a".repeat(64),"COMMITTED",List.of()),"CLOSED");
        var failed=new RuntimeInstanceOperationService.FailureReceipt("new",1,"FAILED","a".repeat(64),oldBoot,List.of());
        assertTrue(RuntimeInstanceOperationService.preSwitchFailure("STAGING",failed));
        var current=new ManagedProtocol.BootRecord(oldBoot.revision(),oldBoot.active(),null,new ManagedProtocol.BootPending("new","a".repeat(64),"COMMITTED",List.of()),"CLOSED");
        assertFalse(RuntimeInstanceOperationService.preSwitchFailure("STAGING",new RuntimeInstanceOperationService.FailureReceipt("new",1,"FAILED","a".repeat(64),current,List.of())));
    }
    @Test void noSourceFirstInstallCanOnlyReportBlockedWithoutInventingDigest() {
        var boot=new ManagedProtocol.BootRecord(ManagedProtocol.Decimal.of(1),null,null,new ManagedProtocol.BootPending("initial","b".repeat(64),"VERIFYING",List.of()),"CLOSED");
        assertDoesNotThrow(()->new RuntimeInstanceOperationService.FailureReceipt("initial",1,"BLOCKED","",boot,List.of()));
        assertThrows(IllegalArgumentException.class,()->new RuntimeInstanceOperationService.FailureReceipt("initial",1,"FAILED","",boot,List.of()));
        assertDoesNotThrow(()->ManagedProtocol.managed("desiredSnapshot/v1",new ManagedProtocol.DesiredSnapshot(ManagedProtocol.Decimal.of(0),List.of(),List.of(),null)));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1,1,true", "2,2,true", "2,1,false", "1,2,false"})
    void initialCommitUsesTheCurrentAuthorizedWorkerGeneration(long authorizedGeneration,long reportedGeneration,boolean accepted) throws Exception {
        var instances=mock(RuntimeInstanceDao.class);
        var operations=mock(RuntimeInstanceOperationDao.class);
        var control=mock(RuntimeInstanceService.class);
        var jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var service=new RuntimeInstanceOperationService(instances,operations,control,mock(RuntimeReleaseController.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service,"jdbc",jdbc);
        var auth=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        var row=new RuntimeInstanceDO();row.setId(10L);row.setTenantId(7L);row.setManagerEpoch(41L);row.setDesiredRevision(3L);row.setCommitRevision(0L);row.setActiveOperationId(100L);
        when(control.require(auth,true)).thenReturn(row);
        var binding=new BindingSpec(Decimal.of(20),Decimal.of(30),Decimal.of(1),"qca","RUNNING","r1","binding:20:1");
        var op=new RuntimeInstanceOperationDO();op.setId(100L);op.setTenantId(7L);op.setRuntimeInstanceId(10L);op.setRequestId("initial");op.setOperationType("UPGRADE");op.setTargetRelease("r1");op.setTargetDigest("b".repeat(64));op.setPhase("VERIFYING");op.setOpVersion(0L);
        op.setFrozenInventory(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("bindings",List.of(binding))));
        when(operations.findByRequest(7L,10L,"initial")).thenReturn(op);
        when(operations.updatePhase(any(),anyLong(),eq("VERIFYING"))).thenReturn(1);
        when(instances.compareAndSetActiveOperation(7L,10L,41L,100L,null)).thenReturn(1);
        when(jdbc.queryForObject(startsWith("SELECT worker_generation"),eq(Long.class),eq(7L),eq(10L),eq(20L))).thenReturn(authorizedGeneration);
        var before=new BootRecord(Decimal.of(1),null,null,new BootPending("initial",op.getTargetDigest(),"VERIFYING",List.of()),"CLOSED");
        var after=new BootRecord(Decimal.of(2),op.getTargetDigest(),null,new BootPending("initial",op.getTargetDigest(),"COMMITTED",List.of()),"CLOSED");
        var worker=new WorkerSnapshot(Decimal.of(20),Decimal.of(reportedGeneration),"unit-20-"+reportedGeneration,"new-birth","/owned/root20",Decimal.of(1),"IDLE",List.of(),List.of(),"new-installation");
        var receipt=new RuntimeInstanceOperationService.CandidateReceipt("initial",op.getTargetDigest(),Decimal.of(2),after,List.of(),List.of(),List.of(worker),before);
        var proof=new RuntimeInstanceOperationService.CommitProof("initial",Decimal.of(41),receipt);
        if(accepted) {
            var ack=service.confirmProof(auth,proof);
            assertEquals("COMMITTED",ack.phase());
            assertEquals(Decimal.of(2),ack.controlFence().commitRevision());
            assertEquals("CLOSED",row.getAdmissionState());
            verify(control).save(row,3L);
            verify(instances).compareAndSetActiveOperation(7L,10L,41L,100L,null);
        } else {
            assertEquals("candidate binding generation mismatch",assertThrows(IllegalStateException.class,()->service.confirmProof(auth,proof)).getMessage());
            verify(operations,never()).updatePhase(any(),anyLong(),anyString());
            verify(control,never()).save(any(),anyLong());
            verify(instances,never()).compareAndSetActiveOperation(anyLong(),anyLong(),anyLong(),any(),any());
        }
    }
    @Test void historicalReadyFrozenManagerProjectionDoesNotRewriteStoredBytesOrStoppedIntent() throws Exception {
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var original="{\"bindings\":[{\"desiredState\":\"READY\"},{\"desiredState\":\"STOPPED\"},{\"desiredState\":\"UNKNOWN\"}],\"deployments\":[{\"desiredState\":\"READY\"}],\"previousRelease\":\"prior\"}";
        var op=new RuntimeInstanceOperationDO();op.setId(1L);op.setRuntimeInstanceId(2L);op.setOperationType("UPGRADE");op.setRequestId("old");op.setPhase("REQUESTED");op.setOpVersion(0L);op.setTargetRelease("r");op.setTargetDigest("a".repeat(64));op.setFrozenInventory(original);
        var wire=(java.util.Map<?,?>)RuntimeControlController.snapshot(op);
        var projected=json.readTree((String)wire.get("frozenInventory"));
        assertEquals("RUNNING",projected.path("bindings").get(0).path("desiredState").asText());
        assertEquals("STOPPED",projected.path("bindings").get(1).path("desiredState").asText());
        assertEquals("UNKNOWN",projected.path("bindings").get(2).path("desiredState").asText());
        assertEquals("RUNNING",projected.path("deployments").get(0).path("desiredState").asText());
        assertEquals(original,op.getFrozenInventory());
    }
    @Test void signedUpgradeReplacesRunningAndContinuationOnlyButNeverStartsStoppedBinding() throws Exception {
        var instances=mock(RuntimeInstanceDao.class);var operations=mock(RuntimeInstanceOperationDao.class);var control=mock(RuntimeInstanceService.class);var jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var service=new RuntimeInstanceOperationService(instances,operations,control,mock(RuntimeReleaseController.class));org.springframework.test.util.ReflectionTestUtils.setField(service,"jdbc",jdbc);
        var auth=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        var row=new RuntimeInstanceDO();row.setId(10L);row.setTenantId(7L);row.setManagerEpoch(1L);row.setDesiredRevision(5L);row.setCommitRevision(2L);row.setActiveOperationId(100L);when(control.require(auth,true)).thenReturn(row);
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var specs=List.of(new BindingSpec(Decimal.of(20),Decimal.of(30),Decimal.of(1),"qoder","RUNNING","r2","binding:20:1"),new BindingSpec(Decimal.of(21),Decimal.of(30),Decimal.of(1),"qoder","NO_NEW_ASSIGNMENTS","r2","binding:21:1"),new BindingSpec(Decimal.of(22),Decimal.of(30),Decimal.of(1),"qoder","STOPPED","r2","binding:22:1"));
        var op=new RuntimeInstanceOperationDO();op.setId(100L);op.setTenantId(7L);op.setRuntimeInstanceId(10L);op.setRequestId("mixed-upgrade");op.setOperationType("UPGRADE");op.setTargetRelease("r2");op.setTargetDigest("b".repeat(64));op.setPhase("DRAINING");op.setOpVersion(0L);op.setFrozenInventory(json.writeValueAsString(Map.of("bindings",specs)));
        when(operations.findByRequest(7L,10L,"mixed-upgrade")).thenReturn(op);when(operations.updatePhase(any(),anyLong(),anyString())).thenReturn(1);
        when(jdbc.queryForList(startsWith("SELECT worker_generation"),eq(7L),eq(10L),anyLong())).thenReturn(List.of(Map.of("worker_generation",1L)));
        when(jdbc.update(contains("worker_generation=worker_generation+1"),eq(7L),eq(10L),anyLong(),eq(1L))).thenReturn(1);
        var source=new java.util.ArrayList<WorkerSnapshot>();for(long id:List.of(20L,21L,22L))source.add(new WorkerSnapshot(Decimal.of(id),Decimal.of(1),"unit-"+id,"old-"+id,"/owned/root"+id,Decimal.of(1),"STOPPED",List.of(),List.of(),"install"));
        var closed=source.stream().map(w->new RuntimeInstanceOperationService.ClosedWorker(w,true,true,true)).toList();
        service.prepareWorkers(auth,"mixed-upgrade",1,closed);
        verify(jdbc).update(contains("worker_generation=worker_generation+1"),eq(7L),eq(10L),eq(20L),eq(1L));
        verify(jdbc).update(contains("worker_generation=worker_generation+1"),eq(7L),eq(10L),eq(21L),eq(1L));
        verify(jdbc,never()).update(contains("worker_generation=worker_generation+1"),eq(7L),eq(10L),eq(22L),eq(1L));
        var prior=new RuntimeInstanceOperationDO();prior.setTargetDigest("a".repeat(64));prior.setReceipt(json.writeValueAsString(Map.of("receipt",Map.of("actualBootRecord",new BootRecord(Decimal.of(2),"a".repeat(64),null,null,"CLOSED")))));when(operations.findLatestCommittedUpgrade(7L,10L)).thenReturn(prior);
        var before=new BootRecord(Decimal.of(3),"a".repeat(64),null,new BootPending("mixed-upgrade","b".repeat(64),"VERIFYING",source),"CLOSED");
        var after=new BootRecord(Decimal.of(4),"b".repeat(64),"a".repeat(64),new BootPending("mixed-upgrade","b".repeat(64),"COMMITTED",source),"CLOSED");
        var replacements=List.of(new WorkerSnapshot(Decimal.of(20),Decimal.of(2),"next20","new20","/owned/root20",Decimal.of(1),"IDLE",List.of(),List.of(),"install"),new WorkerSnapshot(Decimal.of(21),Decimal.of(2),"next21","new21","/owned/root21",Decimal.of(1),"IDLE",List.of(),List.of(),"install"));
        when(jdbc.queryForObject(startsWith("SELECT worker_generation"),eq(Long.class),eq(7L),eq(10L),anyLong())).thenReturn(2L);
        when(instances.compareAndSetActiveOperation(7L,10L,1L,100L,null)).thenReturn(1);op.setPhase("VERIFYING");
        var missing=new RuntimeInstanceOperationService.CandidateReceipt("mixed-upgrade","b".repeat(64),Decimal.of(4),after,source,closed,List.of(replacements.getFirst()),before);
        assertThrows(IllegalStateException.class,()->service.confirmProof(auth,new RuntimeInstanceOperationService.CommitProof("mixed-upgrade",Decimal.of(1),missing)));
        var receipt=new RuntimeInstanceOperationService.CandidateReceipt("mixed-upgrade","b".repeat(64),Decimal.of(4),after,source,closed,replacements,before);
        assertEquals("COMMITTED",service.confirmProof(auth,new RuntimeInstanceOperationService.CommitProof("mixed-upgrade",Decimal.of(1),receipt)).phase());
        assertEquals("NO_NEW_ASSIGNMENTS",json.readTree(op.getFrozenInventory()).path("bindings").get(1).path("desiredState").asText());
        verify(jdbc,never()).update(contains("desired_state"),any(Object[].class));
    }

}
