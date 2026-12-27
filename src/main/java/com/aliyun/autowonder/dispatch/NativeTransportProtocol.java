package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy.ProviderConfig;
import java.util.Objects;

/** Architecture-private model transport identity. Never action, tool, result or MCP authority.
 * OS/config digests are assertions of the authenticated local owner, not platform observations.
 */
public final class NativeTransportProtocol {
    public static final String SCHEMA="nativeTransportPermit/v1";
    public static final String PURPOSE="native-model-transport/v1";
    private NativeTransportProtocol() {}
    public record NativeLifetimeRef(InstanceRef instanceRef, Decimal executorId, Decimal workerGeneration,
            String workerInvocationId, String workerBootId, String workerProcessBirthId, String nativeLifetimeId,
            ProviderConfig provider, String launchDigestRef, String securityDigestRef, String accountDigestRef,
            String environmentDigestRef, String nativeProcessBirthId, String containmentRef,
            String physicalReservationRef, String usageConsumerRef) {
        public NativeLifetimeRef {
            com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("instanceRef/v1",instanceRef);
            if(executorId==null || executorId.value()<=0 || workerGeneration==null || workerGeneration.value()<=0 || provider==null)
                throw invalid();
            for(String value:new String[]{workerInvocationId,workerBootId,workerProcessBirthId,nativeLifetimeId,
                    nativeProcessBirthId,containmentRef,physicalReservationRef,usageConsumerRef}) opaque(value);
            for(String value:new String[]{launchDigestRef,securityDigestRef,accountDigestRef,environmentDigestRef})
                if(value==null || !value.matches("sha256:[a-f0-9]{64}")) throw invalid();
        }
        @Override public String toString(){return "NativeLifetimeRef[REDACTED]";}
    }
    public record AdmitRequest(ExecutionGrant originalGrant,String reservationRef,NativeLifetimeRef nativeLifetimeRef) {
        @Override public String toString(){return "NativeTransportAdmit[REDACTED]";}
    }
    public record RenewRequest(NativeLifetimeRef nativeLifetimeRef,String identitySeal) {
        @Override public String toString(){return "NativeTransportRenew[REDACTED]";}
    }
    public record NativeTransportPermit(String schema,String purpose,NativeLifetimeRef nativeLifetimeRef,
            String identitySeal,String issuedAt,String expiresAt,String serverTime) {
        @Override public String toString(){return "NativeTransportPermit[REDACTED]";}
    }
    static void opaque(String value) {
        if(value==null || !value.matches("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,255}")) throw invalid();
    }
    static SecurityException invalid(){return new SecurityException("invalid native transport identity");}
}
