package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionOwnershipServiceTest {
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final InstanceRef instance = new InstanceRef("installation-A", Decimal.of(10), Decimal.of(7), Decimal.of(7));
    private final ExecutionFence fence = new ExecutionFence(Decimal.of(20), Decimal.of(3), Decimal.of(5), Decimal.of(30), null, Decimal.of(1));
    private ManagedExecutionGrant signer() {
        byte[] key = new byte[32]; Arrays.fill(key, (byte) 19);
        return new ManagedExecutionGrant(key, Clock.fixed(now, ZoneOffset.UTC));
    }
    @Test void signedGrantBindsFullIdentityReservationScopeAndExpiry() {
        var signer = signer();
        var grant = signer.issue(instance, fence, "reservation-A", now.plusSeconds(90));
        var verified = signer.verify(grant);
        assertEquals(instance, verified.instanceRef());
        assertEquals(fence, verified.grant().fence());
        assertEquals("reservation-A", verified.reservationId());
        assertEquals(now.plusSeconds(90).toString(), verified.grant().expiresAt());
        assertFalse(verified.toString().contains(grant.credentialRef()));
    }
    @Test void signingRejectsInvalidFenceAndOverlongLease() {
        var signer = signer();
        var invalid = new ExecutionFence(fence.executorId(), fence.workerGeneration(), Decimal.of(0), fence.dispatchId(), null, fence.attempt());
        assertThrows(IllegalArgumentException.class, () -> signer.issue(instance, invalid, "reservation-A", now.plusSeconds(90)));
        assertThrows(IllegalArgumentException.class, () -> signer.issue(instance, fence, "reservation-A", now.plusSeconds(91)));
    }
    @Test void admittedGrantCapsDatabaseLeaseAtOneIssuerClockReading() {
        Instant issueTime = now.minusMillis(53);
        var clock = new Clock() {
            int reads;
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(issueTime, zone); }
            public Instant instant() { return issueTime.minusMillis(reads++); }
        };
        var signer = new ManagedExecutionGrant(new byte[32], clock);
        Instant databaseExpiry = now.plusSeconds(90);
        var grant = signer.issueForAdmittedLease(instance, fence, "reservation-A", databaseExpiry);
        assertEquals(1, clock.reads);
        assertEquals(issueTime.plusSeconds(90), Instant.parse(grant.expiresAt()));
        assertTrue(Instant.parse(grant.expiresAt()).isBefore(databaseExpiry));
        assertEquals(fence, signer.verify(grant).grant().fence());
    }

    @Test void admittedGrantPreservesShorterOrExactLeaseAndRejectsExpired() {
        var signer = signer();
        for (int seconds : new int[]{45, 90}) {
            var expiry = now.plusSeconds(seconds);
            var grant = signer.issueForAdmittedLease(instance, fence, "reservation-A", expiry);
            assertEquals(expiry, Instant.parse(signer.verify(grant).grant().expiresAt()));
        }
        assertThrows(IllegalArgumentException.class,
                () -> signer.issueForAdmittedLease(instance, fence, "reservation-A", now));
        assertThrows(IllegalArgumentException.class,
                () -> signer.issue(instance, fence, "reservation-A", now.plusSeconds(91)));
    }

    @Test void sameSignedInstantSurvivesGoFractionalSecondSerialization() {
        var signer = signer();
        for (var pair : new String[][] {{"120", "12"}, {"100", "1"}, {"010", "01"}}) {
            var expires = Instant.parse("2026-11-11T00:01:00." + pair[0] + "Z");
            var original = signer.issue(instance, fence, "reservation-A", expires);
            var returned = new ExecutionGrant(fence, "2026-11-11T00:01:00." + pair[1] + "Z", original.credentialRef());
            assertEquals(expires, Instant.parse(returned.expiresAt()));
            assertDoesNotThrow(() -> signer.verify(returned));
            assertDoesNotThrow(() -> signer.verifyForRenewal(returned));
            var changed = new ExecutionGrant(fence, expires.plusNanos(1).toString(), original.credentialRef());
            assertThrows(SecurityException.class, () -> signer.verify(changed));
        }
    }
    @Test void rawDtoChangedFenceOrExpiryIsNotProof() {
        var signer = signer();
        var grant = signer.issue(instance, fence, "reservation-A", now.plusSeconds(90));
        assertThrows(SecurityException.class, () -> signer.verify(new ExecutionGrant(fence, grant.expiresAt(), "valid")));
        var other = new ExecutionFence(fence.executorId(), fence.workerGeneration(), Decimal.of(6), fence.dispatchId(), null, fence.attempt());
        assertThrows(SecurityException.class, () -> signer.verify(new ExecutionGrant(other, grant.expiresAt(), grant.credentialRef())));
        assertThrows(SecurityException.class, () -> signer.verify(new ExecutionGrant(fence, now.plusSeconds(91).toString(), grant.credentialRef())));
    }
    @Test void expiredProofCanOnlyBeParsedForAuthenticatedSameOwnerRenewal() {
        byte[] key=new byte[32]; Arrays.fill(key,(byte)19);
        var grant=signer().issue(instance,fence,"reservation-A",now.plusSeconds(90));
        var later=new ManagedExecutionGrant(key,Clock.fixed(now.plusSeconds(91),ZoneOffset.UTC));
        assertThrows(SecurityException.class,()->later.verify(grant));
        assertEquals(fence,later.verifyForRenewal(grant).grant().fence());
    }
    @Test void expiredGrantCannotAuthorizeOrRenewAndDifferentPlatformKeyRejects() {
        var signer = signer();
        var grant = signer.issue(instance, fence, "reservation-A", now.plusSeconds(90));
        byte[] key = new byte[32]; Arrays.fill(key, (byte) 19);
        var expired = new ManagedExecutionGrant(key, Clock.fixed(now.plusSeconds(90), ZoneOffset.UTC));
        assertThrows(SecurityException.class, () -> expired.verify(grant));
        key[0] = 20;
        assertThrows(SecurityException.class, () -> new ManagedExecutionGrant(key, Clock.fixed(now, ZoneOffset.UTC)).verify(grant));
    }
}
