package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RuntimeClientMaintenanceServiceTest {
    final RuntimeInstanceService instances=mock(RuntimeInstanceService.class);
    final RuntimeInstanceOperationService operations=mock(RuntimeInstanceOperationService.class);
    final RuntimeReleaseController releases=mock(RuntimeReleaseController.class);
    final RuntimeManagementService management=mock(RuntimeManagementService.class);
    final PlatformBrandingService branding=mock(PlatformBrandingService.class);
    final RuntimeClientMaintenanceService service=new RuntimeClientMaintenanceService(instances,operations,releases,management,branding);
    final InstanceAuth auth=new InstanceAuth(7,21,42,Scope.MANAGER);
    final RuntimeInstanceDO row=new RuntimeInstanceDO();
    RuntimeClientMaintenanceServiceTest() {
        row.setId(21L);row.setInstallationId("bootstrap-existing");row.setObservedRelease("0.4.1");row.setManagerEpoch(3L);row.setLifecycleState("READY");
        when(instances.require(auth,false)).thenReturn(row);
        when(instances.manifest(row)).thenReturn(manifest("0.4.1","a","darwin"));
        when(releases.recommendedVersion()).thenReturn("0.4.2");
        when(releases.recommended("darwin","arm64")).thenReturn(manifest("0.4.2","b","darwin"));
        when(branding.effectivePublicBaseUrl()).thenReturn("https://runtime.example");
        when(management.summary(row)).thenReturn(new RuntimeManagementService.Summary("21","bootstrap-existing","Name","READY","OPEN",true,null,"0.4.1","1","1",null,null,null));
    }
    private static RuntimeReleaseController.SignedManifest manifest(String version,String digest,String os) {
        return new RuntimeReleaseController.SignedManifest(1,version,os,"arm64","/artifact",digest.repeat(64),"manager",1,"key",List.of(),"");
    }
    private static List<String> localShells() {
        return java.nio.file.Files.isExecutable(java.nio.file.Path.of("/bin/zsh"))
                ?List.of("/bin/bash","/bin/zsh"):List.of("/bin/bash");
    }
    @Test void foregroundMaintenanceUsesRetainedUserEntryWithoutInstallerOrElevation() throws Exception {
        row.setResourceSummary("{\"runtimeMode\":\"foreground\"}");
        var plan=service.plan(auth);
        assertTrue(plan.command().startsWith("printf "));
        assertTrue(plan.command().contains("\"$AUTOWONDER_MANAGED_ROOT/autowonder-daemon\" runtime maintain"));
        assertTrue(plan.command().contains("export AUTOWONDER_MANAGED_ROOT="));
        assertTrue(plan.command().contains("--action 'UPGRADE' --version '0.4.2' --digest '"+"b".repeat(64)+"'"));
        assertFalse(plan.command().contains("curl"));assertFalse(plan.command().contains("sudo"));assertFalse(plan.command().contains("launchctl"));
        var syntax=new ProcessBuilder("/bin/bash","-n","-c",plan.command()).start();assertEquals(0,syntax.waitFor());
        row.setObservedRelease("0.4.2");
        assertEquals("RECONNECT",service.plan(auth).action());
        assertFalse(service.plan(auth).command().contains("--version"));
    }
    @Test void foregroundCommandPrintsDirectoryAndTargetInBothLanguagesAndPreservesNativeExit() throws Exception {
        row.setResourceSummary("{\"runtimeMode\":\"foreground\"}");
        row.setObservedRelease("0.4.2");
        java.nio.file.Path root=java.nio.file.Files.createTempDirectory("runtime original ' directory ");
        java.nio.file.Path nativeEntry=root.resolve("autowonder-daemon");
        java.nio.file.Files.writeString(nativeEntry,"#!/bin/bash\nprintf 'ARG=%s\\n' \"$@\"\nexit 19\n");
        assertTrue(nativeEntry.toFile().setExecutable(true));
        try {
            for(var locale:List.of(java.util.Locale.SIMPLIFIED_CHINESE,java.util.Locale.US)) {
                org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
                var command=service.plan(auth).command();
                for(String shell:localShells()) {
                    var process=new ProcessBuilder(shell,"-c",command).redirectErrorStream(true);
                    process.environment().put("AUTOWONDER_MANAGED_ROOT",root.toString());
                    var running=process.start();
                    var output=new String(running.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
                    assertEquals(19,running.waitFor(),output);
                    assertTrue(output.contains("AUTOWONDER_MANAGED_ROOT="+root),output);
                    assertTrue(output.contains(locale.equals(java.util.Locale.US)?"Target runtime: 21; target installation: bootstrap-existing.":"目标运行时：21；目标安装身份：bootstrap-existing。"),output);
                    assertFalse(output.contains("\nexport AUTOWONDER_MANAGED_ROOT=\"/"),output);
                    assertTrue(output.contains("ARG=runtime\nARG=maintain\nARG=--server-url\nARG=https://runtime.example\nARG=--runtime-instance-id\nARG=21\nARG=--installation-id\nARG=bootstrap-existing\nARG=--action\nARG=RECONNECT\n"),output);
                }
            }
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
            java.nio.file.Files.deleteIfExists(nativeEntry);
            java.nio.file.Files.deleteIfExists(root);
        }
    }
    @Test void reportedDirectoryOverridesUnrelatedShellRootAndIsSafelyQuoted() throws Exception {
        row.setObservedRelease("0.4.2");
        java.nio.file.Path root=java.nio.file.Files.createTempDirectory("runtime $(false) ' root ");
        java.nio.file.Path entry=root.resolve("autowonder-daemon");
        java.nio.file.Files.writeString(entry,"#!/bin/bash\nprintf 'SELECTED=%s\\n' \"$AUTOWONDER_MANAGED_ROOT\"\nexit 23\n");
        assertTrue(entry.toFile().setExecutable(true));
        row.setResourceSummary(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of("runtimeMode","foreground","installation",java.util.Map.of("directory",root.toString(),"installationId","bootstrap-existing","runtimeInstanceId","21"))));
        try {
            var plan=service.plan(auth);
            assertEquals(root.toString(),plan.installationDirectory());
            for(String shell:localShells()) {
                var process=new ProcessBuilder(shell,"-c",plan.command()).redirectErrorStream(true);
                process.environment().put("AUTOWONDER_MANAGED_ROOT","/wrong/other-runtime");
                var running=process.start();var output=new String(running.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
                assertEquals(23,running.waitFor(),output);
                assertTrue(output.contains("SELECTED="+root+"\n"),output);
                assertTrue(output.contains("AUTOWONDER_MANAGED_ROOT="+root+"\n"),output);
            }
        } finally { java.nio.file.Files.deleteIfExists(entry);java.nio.file.Files.deleteIfExists(root); }
    }
    @Test void staleForeignOrMalformedDirectoryReportsNeverSelectAnInstallation() throws Exception {
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        for(String path:List.of("relative/root","/","/a/../b","/a\ncommand","/a/./b")) {
            row.setResourceSummary(json.writeValueAsString(java.util.Map.of("runtimeMode","foreground","installation",java.util.Map.of("directory",path,"installationId","bootstrap-existing","runtimeInstanceId","21"))));
            assertNull(service.plan(auth).installationDirectory());
        }
        for(var identity:List.of(java.util.Map.of("installationId","old-installation","runtimeInstanceId","21"),java.util.Map.of("installationId","bootstrap-existing","runtimeInstanceId","22"))) {
            var report=new java.util.HashMap<String,String>(identity);report.put("directory","/another/root");
            row.setResourceSummary(json.writeValueAsString(java.util.Map.of("runtimeMode","foreground","installation",report)));
            var plan=service.plan(auth);assertNull(plan.installationDirectory());
            assertFalse(plan.command().contains("export AUTOWONDER_MANAGED_ROOT='/another/root'"));
        }
    }
    @Test void commandRetainsInstallationAndPinsTargetWithoutIssuingAnyCredential() throws Exception {
        var plan=service.plan(auth);
        assertEquals("UPGRADE",plan.action());assertEquals("0.4.2",plan.targetVersion());assertEquals("b".repeat(64),plan.targetDigest());
        assertTrue(plan.command().contains("'21' 'bootstrap-existing' 'UPGRADE' '0.4.2'"));
        assertFalse(plan.command().contains("--token"));assertFalse(plan.command().contains("registration"));
        var bash=new ProcessBuilder("/bin/bash","-n","-c",plan.command()).start();assertEquals(0,bash.waitFor());
        var script=new ProcessBuilder("/bin/bash","-n").start();script.getOutputStream().write(service.script("macos").getBytes(StandardCharsets.UTF_8));script.getOutputStream().close();assertEquals(0,script.waitFor());
        verify(instances,never()).register(any(),any());
    }
    @Test void newerAndUnknownLocalVersionsReconnectWithoutDowngradeOrRegistryFetch() {
        for(String version:List.of("0.4.3","0.4.2","0.4.3-beta.local")) {
            row.setObservedRelease(version);var plan=service.plan(auth);
            assertEquals("RECONNECT",plan.action());assertNull(plan.targetDigest());
            assertTrue(plan.command().contains("'RECONNECT' '' ''"));
        }
        verify(releases,never()).recommended(anyString(),anyString());
    }
    @Test void missingReleaseStillProvidesAReconnectCommand() {
        when(releases.recommended("darwin","arm64")).thenThrow(new IllegalStateException("fixture release unavailable"));
        var plan=service.plan(auth);assertEquals("RELEASE_UNAVAILABLE",plan.reason());assertEquals("RECONNECT",plan.action());assertNotNull(plan.command());
    }
    @Test void upgradeSubmitsOnlyTheDisplayedDigestAndPreservesOriginalInstance() {
        var result=new RuntimeInstanceOperationDO();when(operations.requestOperation(eq(auth),any(),eq("darwin"),eq("arm64"))).thenReturn(result);
        assertSame(result,service.upgrade(auth,new RuntimeClientMaintenanceService.Upgrade("client-request","0.4.2","b".repeat(64))));
        verify(operations).requestOperation(eq(auth),argThat(r->r.requestId().equals("client-request") && r.targetRelease().equals("0.4.2") && r.targetDigest().equals("b".repeat(64))),eq("darwin"),eq("arm64"));
        assertThrows(BizException.class,()->service.upgrade(auth,new RuntimeClientMaintenanceService.Upgrade("changed","0.4.2","c".repeat(64))));
    }
    @Test void activeUpgradeUsesFrozenTargetAndStopIsNeverCanceled() {
        var op=new RuntimeInstanceOperationDO();op.setRequestId("existing");op.setOperationType("UPGRADE");op.setPhase("STAGING");op.setTargetRelease("0.4.4");op.setTargetDigest("d".repeat(64));
        when(operations.activeOperation(auth)).thenReturn(op);
        when(operations.requestedOperation(auth,"existing")).thenReturn(op);
        assertSame(op,service.upgrade(auth,new RuntimeClientMaintenanceService.Upgrade("new","0.4.4","d".repeat(64))));
        verify(operations,never()).requestOperation(any(),any(),anyString(),anyString());
        op.setOperationType("STOP");
        assertEquals("OPERATION_ACTIVE",service.plan(auth).reason());
        assertThrows(BizException.class,()->service.upgrade(auth,new RuntimeClientMaintenanceService.Upgrade("new","0.4.2","b".repeat(64))));
        verify(operations,never()).advance(any(),anyString(),anyString(),anyLong(),anyLong());
    }
    @Test void nonManagerAndWrongWorkspaceCannotReadOrRunMaintenance() {
        assertThrows(SecurityException.class,()->service.plan(new InstanceAuth(7,21,42,Scope.REGISTRATION)));
        assertThrows(SecurityException.class,()->service.plan(new InstanceAuth(7,21,42,Scope.BOOTSTRAP)));
        var foreign=new InstanceAuth(7,21,99,Scope.MANAGER);
        when(instances.require(foreign,false)).thenThrow(new SecurityException("not authorized"));
        assertThrows(SecurityException.class,()->service.plan(foreign));
        verifyNoInteractions(releases,operations);
    }
    @Test void watcherReadsExactOperationAndOtherOperatingSystemsDoNotGetAFakeCommand() {
        var failed=new RuntimeInstanceOperationDO();failed.setRequestId("watched");failed.setOperationType("UPGRADE");failed.setPhase("FAILED");
        when(operations.requestedOperation(auth,"watched")).thenReturn(failed);
        assertEquals("FAILED",service.plan(auth,"watched").observedOperation().phase());
        when(instances.manifest(row)).thenReturn(manifest("0.4.1","a","windows"));
        when(releases.recommended("windows","arm64")).thenReturn(manifest("0.4.2","b","windows"));
        assertNull(service.plan(auth).command());assertEquals("OS_UNSUPPORTED",service.plan(auth).reason());
        assertThrows(IllegalArgumentException.class,()->service.script("windows"));
    }
    @Test void maintenanceConflictIsBilingualAndKeepsItsDiagnostic() {
        var failure=assertThrows(BizException.class,()->service.upgrade(auth,new RuntimeClientMaintenanceService.Upgrade("r","0.4.2","c".repeat(64))));
        assertEquals("runtime maintenance target changed or an operation is active",failure.getMessage());
        assertEquals("运行时暂无可用升级目标，或维护状态已发生变化。请刷新后重试。",com.aliyun.autowonder.common.i18n.SystemMessages.render(failure.getMessageKey(),failure.getMessageArgs(),failure.getMessage(),java.util.Locale.SIMPLIFIED_CHINESE));
        assertEquals("No runtime upgrade target is available, or the maintenance state has changed. Refresh and try again.",com.aliyun.autowonder.common.i18n.SystemMessages.render(failure.getMessageKey(),failure.getMessageArgs(),failure.getMessage(),java.util.Locale.US));
        assertEquals("runtime maintenance target changed or an operation is active",failure.getMessage());
    }
    @Test void existingPageRequestWithoutATargetResolvesItBeforeConstructingTheStrictOperation() {
        var maintenance=mock(RuntimeClientMaintenanceService.class);
        var controller=new RuntimeInstanceController(instances,operations);
        org.springframework.test.util.ReflectionTestUtils.setField(controller,"clientMaintenance",maintenance);
        var principal=new RuntimeInstanceService.AuthenticatedPrincipal(42,42);
        var plan=service.plan(auth);
        when(maintenance.plan(principal,21)).thenReturn(plan);
        var queued=new RuntimeInstanceOperationDO();queued.setId(1L);queued.setRuntimeInstanceId(21L);queued.setOpVersion(0L);queued.setOperationType("UPGRADE");queued.setRequestId("ui-request");queued.setPhase("REQUESTED");queued.setTargetRelease("0.4.2");queued.setTargetDigest("b".repeat(64));queued.setFrozenInventory("{}");
        when(maintenance.upgrade(eq(principal),eq(21L),any())).thenReturn(queued);
        try {
            com.aliyun.autowonder.context.AutoWonderContext.get().setCurrentWorkspaceId(42L);
            assertDoesNotThrow(()->controller.operation("21",new RuntimeInstanceController.Operation("ui-request","UPGRADE",null,null)));
            verify(maintenance).upgrade(eq(principal),eq(21L),argThat(r->r.targetRelease().equals("0.4.2") && r.targetDigest().equals("b".repeat(64)) && r.requestId().equals("ui-request")));
            assertThrows(IllegalArgumentException.class,()->controller.operation("21",new RuntimeInstanceController.Operation("partial","UPGRADE","0.4.2",null)));
        } finally {com.aliyun.autowonder.context.AutoWonderContext.destroy();}
    }
    @Test void reconnectFindsScopedAndLegacyRootsWithoutExportingToTheShell(@org.junit.jupiter.api.io.TempDir java.nio.file.Path home) throws Exception {
        row.setResourceSummary("{\"runtimeMode\":\"foreground\"}");
        row.setObservedRelease("0.4.2");
        String command=service.plan(auth).command();
        for(String directory:List.of(".autowonder/managed",".aw-r21")) {
            var root=java.nio.file.Files.createDirectories(home.resolve(directory));
            java.nio.file.Files.writeString(root.resolve("current.json"),"{\"config\":{\"instanceRef\":{\"runtimeInstanceId\":\"21\"}}}");
            var daemon=java.nio.file.Files.writeString(root.resolve("autowonder-daemon"),"#!/bin/sh\nprintf 'selected=%s\\n' \"$AUTOWONDER_MANAGED_ROOT\"\n");
            assertTrue(daemon.toFile().setExecutable(true));
            for(String shell:localShells()) {
                var builder=new ProcessBuilder(shell,"-ec",command+"\nprintf 'after=%s\\n' \"$AUTOWONDER_MANAGED_ROOT\"").redirectErrorStream(true);
                builder.environment().put("HOME",home.toString());
                builder.environment().remove("AUTOWONDER_MANAGED_ROOT");
                var process=builder.start();
                String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
                assertEquals(0,process.waitFor(),output);
                assertTrue(output.endsWith("selected="+root+"\nafter=\n"),output);
            }
        }
    }
}
