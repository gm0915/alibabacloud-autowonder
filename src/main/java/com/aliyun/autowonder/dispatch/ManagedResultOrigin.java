package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;

/** Durable provenance only. This value and its capsule are never accepted as execution authority. */
public record ManagedResultOrigin(InstanceRef instanceRef, ExecutionFence fence,
                                  ExecutionOwnershipService.ExecutionScope executionScope,
                                  Decimal deliveryRoundId, String snapshotSha256, String providerConfigSha256) {
    public ManagedResultOrigin {
        ManagedProtocol.managed("instanceRef/v1",instanceRef);
        ManagedProtocol.managed("executionFence/v1",fence);
        if(instanceRef.tenantId().value()!=instanceRef.workspaceId().value() || executionScope==null
                || executionScope.reservationId()==null || executionScope.reservationId().isBlank() || executionScope.reservationId().length()>128
                || executionScope.executionRoot()==null || executionScope.executionRoot().isBlank() || executionScope.executionRoot().length()>4096
                || executionScope.operationRef()==null || executionScope.operationRef().isBlank() || executionScope.operationRef().length()>256
                || (deliveryRoundId==null)!=(snapshotSha256==null)
                || snapshotSha256!=null && !snapshotSha256.matches("[a-f0-9]{64}")
                || providerConfigSha256==null || !providerConfigSha256.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("invalid result origin");
    }
}
