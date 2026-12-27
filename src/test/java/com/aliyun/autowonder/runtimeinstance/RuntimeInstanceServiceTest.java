package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RuntimeInstanceServiceTest {
    @Test
    void registrationDoesNotUseNetworkIdentity() {
        var a = new RuntimeInstanceService.RegistrationRequest("A", "same-IP");
        var b = new RuntimeInstanceService.RegistrationRequest("B", "same-IP");
        assertNotEquals(a.installationId(), b.installationId());
        assertThrows(
                IllegalArgumentException.class,
                () -> new RuntimeInstanceService.AuthenticatedPrincipal(1, 0));
    }

    @Test
    void handoffCannotAcceptAnOpaqueEvidenceReferenceAsProof() {
        var request =
                new RuntimeInstanceService.BindingHandoffRequest(
                        7, 7, 11, 21, "legacy", null, "handoff-1");
        assertEquals("legacy", request.expectedMode());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new RuntimeInstanceService.BindingHandoffRequest(
                                7, 7, 11, 21, null, null, "handoff-1"));
    }
}
