package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.time.*;

class RuntimeCredentialServiceTest {
    @Test
    void scopesExpiryAndRotationAreIndependent() {
        var s =
                new RuntimeCredentialService(
                        Clock.fixed(Instant.parse("2026-11-11T00:00:00Z"), ZoneOffset.UTC));
        var state = s.create();
        var bootstrap = s.issue(state, 1, 2, 3, RuntimeCredentialService.Scope.BOOTSTRAP);
        var manager = s.issue(state, 1, 2, 3, RuntimeCredentialService.Scope.MANAGER);
        assertEquals(
                RuntimeCredentialService.Scope.BOOTSTRAP, s.authenticate(state, bootstrap).scope());
        assertThrows(SecurityException.class, () -> s.authenticate(state, manager + "x"));
        var rotated = s.rotateManager(state);
        assertNotEquals(manager, s.issue(rotated, 1, 2, 3, RuntimeCredentialService.Scope.MANAGER));
        assertEquals(
                RuntimeCredentialService.Scope.BOOTSTRAP,
                s.authenticate(rotated, bootstrap).scope());
        assertEquals(
                RuntimeCredentialService.Scope.MANAGER, s.authenticate(rotated, manager).scope());
        assertThrows(
                SecurityException.class,
                () -> s.authenticate(s.revokePreviousManager(rotated), manager));
    }

    @Test
    void expiryAndScopeTamperingAreRejected() {
        var start = Instant.parse("2026-11-11T00:00:00Z");
        var old = new RuntimeCredentialService(Clock.fixed(start, ZoneOffset.UTC));
        var state = old.create();
        var token = old.issue(state, 7, 11, 7, RuntimeCredentialService.Scope.REGISTRATION);
        var later =
                new RuntimeCredentialService(Clock.fixed(start.plusSeconds(601), ZoneOffset.UTC));
        assertThrows(SecurityException.class, () -> later.authenticate(state, token));
        var parts = token.split("\\.");
        String payload =
                new String(
                                java.util.Base64.getUrlDecoder().decode(parts[1]),
                                java.nio.charset.StandardCharsets.UTF_8)
                        .replace("REGISTRATION", "MANAGER");
        var forged =
                parts[0]
                        + "."
                        + java.util.Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(
                                        payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                        + "."
                        + parts[2];
        assertThrows(SecurityException.class, () -> old.authenticate(state, forged));
    }

    @Test
    void secretResponsesAreRedactedDuringFrameworkDebugFormatting() {
        String secret = "must-never-be-logged";
        assertFalse(
                new RuntimeInstanceService.ManagerAuthorization(secret)
                        .toString()
                        .contains(secret));
        assertFalse(
                new RuntimeInstanceService.BindingAuthorization(
                                ManagedProtocol.Decimal.of(1),
                                ManagedProtocol.Decimal.of(1),
                                secret)
                        .toString()
                        .contains(secret));
        assertFalse(
                new RuntimeInstanceService.InitialAuthorization(
                                ManagedProtocol.Decimal.of(1), secret, secret, null)
                        .toString()
                        .contains(secret));
        assertFalse(
                new RuntimeInstanceService.InstanceRegistration(
                                ManagedProtocol.Decimal.of(1), "i", secret)
                        .toString()
                        .contains(secret));
    }
}
