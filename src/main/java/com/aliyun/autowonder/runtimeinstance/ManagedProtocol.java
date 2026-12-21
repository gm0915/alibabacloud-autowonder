package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.*;

/** Standalone R1 v1 codec. Structural validation grants no execution or control authority.
 * Existing consumers do not use this codec. Legacy bytes are preserved exactly.
 */
public final class ManagedProtocol {
    private ManagedProtocol() {}
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .setSerializationInclusion(JsonInclude.Include.NON_NULL);
    static {
        // Jackson's StringDeserializer otherwise coerces numeric/boolean tokens on some supported versions.
        var strings = new com.fasterxml.jackson.databind.module.SimpleModule();
        strings.addDeserializer(String.class, new JsonDeserializer<>() {
            @Override public String deserialize(JsonParser in, DeserializationContext context) throws IOException {
                if (!in.hasToken(JsonToken.VALUE_STRING)) throw invalid("expected JSON string");
                return in.getText();
            }
        });
        JSON.registerModule(strings);
    }
    public enum Mode { LEGACY, MANAGED }
    public record Envelope(Mode mode, String schema, Object payload, String legacyJson) {}
    @JsonSerialize(using = DecimalSerializer.class)
    @JsonDeserialize(using = DecimalDeserializer.class)
    public record Decimal(long value) {
        public Decimal { if (value < 0) throw invalid("negative decimal"); }
        public static Decimal of(long value) { return new Decimal(value); }
        static Decimal parse(String value) {
            if (value == null || !value.matches("0|[1-9][0-9]*")) throw invalid("noncanonical decimal");
            try { return of(Long.parseLong(value)); }
            catch (NumberFormatException e) { throw invalid("decimal outside signed int64"); }
        }
    }
    public static final class DecimalSerializer extends JsonSerializer<Decimal> {
        @Override public void serialize(Decimal value, JsonGenerator out, SerializerProvider provider) throws IOException {
            out.writeString(Long.toString(value.value()));
        }
    }
    public static final class DecimalDeserializer extends JsonDeserializer<Decimal> {
        @Override public Decimal deserialize(JsonParser in, DeserializationContext context) throws IOException {
            if (!in.hasToken(JsonToken.VALUE_STRING)) throw invalid("decimal must be a JSON string");
            return Decimal.parse(in.getText());
        }
        @Override public Decimal getAbsentValue(DeserializationContext context) { return null; }
        @Override public Decimal getNullValue(DeserializationContext context) { throw invalid("decimal cannot be null"); }
    }
    public record InstanceRef(String installationId, Decimal runtimeInstanceId, Decimal tenantId, Decimal workspaceId) {}
    public record ControlFence(Decimal managerEpoch, Decimal desiredRevision, Decimal commitRevision) {}
    public record ExecutionFence(Decimal executorId, Decimal workerGeneration, Decimal executionEpoch,
        Decimal dispatchId, Decimal conversationTurnId, Decimal attempt) {}
    public record ExecutionGrant(ExecutionFence fence, String expiresAt, String credentialRef) {}
    public record AdmissionTicket(InstanceRef instanceRef, ControlFence controlFence, Decimal executorId,
        Decimal workerGeneration, String requestId, String expiresAt, String resourceReservationId) {}
    public record ExecutionBudget(String reservationId, InstanceRef instanceRef, Decimal executorId,
        Decimal workerGeneration, Decimal executionEpoch, BudgetLimits limits, List<String> privateRoots, List<String> pinnedSharedRefs) {}
    public record BudgetLimits(Decimal localProcessSlots, Decimal remoteSessions, Decimal toolSlots,
        Decimal eventBufferBytes, Decimal diskBytes, Map<String, Decimal> usagePartitions) {}
    public record ProcessRegistrationGrant(String budgetRef, ExecutionFence executionFence, WorkerIdentity workerIdentity) {}
    public record WorkerIdentity(Decimal executorId, Decimal generation, String processBirthId) {}
    public record RecoveryObservation(boolean inventoryComplete,boolean deliveryComplete) {}
    public record WorkerSnapshot(Decimal executorId, Decimal generation, String unitId, String processBirthId,
        String canonicalDataRoot, Decimal storageRevision, String state, List<ExecutionFence> executions, List<String> pins, String proxyScope,
        @JsonInclude(JsonInclude.Include.NON_NULL) RecoveryObservation recovery) {
        public WorkerSnapshot(Decimal executorId,Decimal generation,String unitId,String processBirthId,String canonicalDataRoot,
                Decimal storageRevision,String state,List<ExecutionFence> executions,List<String> pins,String proxyScope) {
            this(executorId,generation,unitId,processBirthId,canonicalDataRoot,storageRevision,state,executions,pins,proxyScope,null);
        }
    }
    public record SessionRef(String providerId, String accountScopeRef, String sessionId,
        EnvironmentRef environmentRef, String adapterContractVersion) {}
    public record EnvironmentRef(String kind, String opaqueId, List<String> capabilities) {}
    public record DesiredSnapshot(Decimal revision, List<BindingSpec> bindings, List<Decimal> tombstones, String nextPageToken) {}
    public record BindingSpec(Decimal executorId, Decimal agentId, Decimal configVersion, String providerId,
        String desiredState, String desiredRelease, String configRef) {}
    public record BootRecord(Decimal revision, String active, String lastGood, BootPending pending, String admissionState) {}
    public record BootPending(String txId, String targetDigest, String phase, List<WorkerSnapshot> frozenInventory) {}
    private static final Map<String, Class<?>> SCHEMAS = Map.ofEntries(
        Map.entry("instanceRef/v1", InstanceRef.class), Map.entry("controlFence/v1", ControlFence.class),
        Map.entry("executionFence/v1", ExecutionFence.class), Map.entry("executionGrant/v1", ExecutionGrant.class),
        Map.entry("admissionTicket/v1", AdmissionTicket.class), Map.entry("executionBudget/v1", ExecutionBudget.class),
        Map.entry("processRegistrationGrant/v1", ProcessRegistrationGrant.class), Map.entry("workerSnapshot/v1", WorkerSnapshot.class),
        Map.entry("sessionRef/v1", SessionRef.class), Map.entry("desiredSnapshot/v1", DesiredSnapshot.class),
        Map.entry("bindingSpec/v1", BindingSpec.class), Map.entry("bootRecord/v1", BootRecord.class));
    public static Envelope decode(String data) {
        try {
            JsonNode node = JSON.readTree(data);
            if (node == null || !node.isObject()) throw invalid("expected object");
            JsonNode schemaValue = node.get("schema");
            if (schemaValue != null && !schemaValue.isNull() && !schemaValue.isTextual()) throw invalid("schema must be a string");
            JsonNode mode = node.get("mode");
            if (mode == null) return new Envelope(Mode.LEGACY, null, null, data);
            if (!mode.isTextual() || mode.textValue().isEmpty()) throw invalid("explicit mode must be a nonempty string");
            if (mode.textValue().equals("legacy")) return new Envelope(Mode.LEGACY, null, null, data);
            if (!mode.textValue().equals("managed")) throw invalid("unsupported mode");
            JsonNode schema = node.get("schema"), payload = node.get("payload");
            if (schema == null || !schema.isTextual() || !SCHEMAS.containsKey(schema.textValue())) throw invalid("unsupported mandatory schema");
            if (payload == null || !payload.isObject()) throw invalid("expected payload object");
            Object typed = JSON.treeToValue(payload, SCHEMAS.get(schema.textValue()));
            validate(typed);
            return new Envelope(Mode.MANAGED, schema.textValue(), typed, null);
        } catch (IOException e) { throw new IllegalArgumentException("invalid managed JSON", e); }
    }
    public static Envelope managed(String schema, Object payload) {
        if (!SCHEMAS.containsKey(schema) || !SCHEMAS.get(schema).isInstance(payload)) throw invalid("payload schema mismatch");
        validate(payload);
        return new Envelope(Mode.MANAGED, schema, payload, null);
    }
    public static String encode(Envelope envelope) {
        if (envelope.mode() == Mode.LEGACY && envelope.legacyJson() != null) return envelope.legacyJson();
        if (envelope.mode() != Mode.MANAGED) throw invalid("legacy envelope requires original JSON");
        managed(envelope.schema(), envelope.payload());
        try { return JSON.writeValueAsString(Map.of("mode", "managed", "schema", envelope.schema(), "payload", envelope.payload())); }
        catch (IOException e) { throw new IllegalArgumentException("invalid managed payload", e); }
    }
    private static void validate(Object value) {
        if (value == null) throw invalid("required object missing");
        switch (value) {
            case InstanceRef v -> { text(v.installationId()); positive(v.runtimeInstanceId(), v.tenantId(), v.workspaceId()); }
            case ControlFence v -> { positive(v.managerEpoch()); nonnegative(v.desiredRevision(), v.commitRevision()); }
            case ExecutionFence v -> {
                positive(v.executorId(), v.workerGeneration(), v.executionEpoch(), v.attempt());
                if ((v.dispatchId() == null) == (v.conversationTurnId() == null)) throw invalid("exactly one business identity required");
                positive(v.dispatchId() == null ? v.conversationTurnId() : v.dispatchId());
            }
            case ExecutionGrant v -> { validate(v.fence()); text(v.credentialRef()); utc(v.expiresAt()); }
            case AdmissionTicket v -> { validate(v.instanceRef()); validate(v.controlFence()); positive(v.executorId(), v.workerGeneration()); text(v.requestId(), v.resourceReservationId()); utc(v.expiresAt()); }
            case ExecutionBudget v -> { validate(v.instanceRef()); text(v.reservationId()); positive(v.executorId(), v.workerGeneration(), v.executionEpoch()); validate(v.limits()); strings(v.privateRoots()); strings(v.pinnedSharedRefs()); }
            case BudgetLimits v -> {
                nonnegative(v.localProcessSlots(), v.remoteSessions(), v.toolSlots(), v.eventBufferBytes(), v.diskBytes());
                if (v.usagePartitions() == null) throw invalid("usagePartitions required");
                v.usagePartitions().forEach((k, d) -> { text(k); nonnegative(d); });
            }
            case ProcessRegistrationGrant v -> {
                text(v.budgetRef()); validate(v.executionFence()); validate(v.workerIdentity());
                if (!v.workerIdentity().executorId().equals(v.executionFence().executorId()) || !v.workerIdentity().generation().equals(v.executionFence().workerGeneration())) throw invalid("worker identity mismatch");
            }
            case WorkerIdentity v -> { positive(v.executorId(), v.generation()); text(v.processBirthId()); }
            case WorkerSnapshot v -> {
                positive(v.executorId(), v.generation(), v.storageRevision()); text(v.unitId(), v.processBirthId(), v.canonicalDataRoot(), v.state(), v.proxyScope());
                items(v.executions()); strings(v.pins());
                for (ExecutionFence f : v.executions()) if (!f.executorId().equals(v.executorId()) || !f.workerGeneration().equals(v.generation())) throw invalid("snapshot worker mismatch");
            }
            case SessionRef v -> { text(v.providerId(), v.accountScopeRef(), v.sessionId(), v.adapterContractVersion()); validate(v.environmentRef()); }
            case EnvironmentRef v -> { if (!Set.of("local", "remote").contains(v.kind() == null ? "" : v.kind())) throw invalid("unsupported environment"); text(v.opaqueId()); strings(v.capabilities()); }
            case DesiredSnapshot v -> { nonnegative(v.revision()); items(v.bindings()); if (v.tombstones() == null) throw invalid("tombstones required"); if(v.revision().value()==0&&(!v.bindings().isEmpty()||!v.tombstones().isEmpty()))throw invalid("initial zero revision must be empty");v.tombstones().forEach(d -> positive(d)); }
            case BindingSpec v -> { positive(v.executorId(), v.agentId(), v.configVersion()); text(v.providerId(), v.desiredState(), v.desiredRelease(), v.configRef()); }
            case BootRecord v -> { nonnegative(v.revision()); text(v.admissionState()); if (v.pending() != null) validate(v.pending()); }
            case BootPending v -> { text(v.txId(), v.targetDigest(), v.phase()); items(v.frozenInventory()); }
            default -> throw invalid("unsupported payload type");
        }
    }
    private static void text(String... values) { for (String value : values) if (value == null || value.isEmpty()) throw invalid("required opaque reference missing"); }
    private static void positive(Decimal... values) { nonnegative(values); for (Decimal value : values) if (value.value() == 0) throw invalid("required positive identity"); }
    private static void nonnegative(Decimal... values) { for (Decimal value : values) if (value == null) throw invalid("required decimal missing"); }
    private static void strings(List<String> values) { if (values == null) throw invalid("required list missing"); values.forEach(v -> text(v)); }
    private static void items(List<?> values) { if (values == null) throw invalid("required list missing"); values.forEach(ManagedProtocol::validate); }
    private static void utc(String value) {
        text(value);
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]+)?(?:Z|[+-]00:00)")) throw invalid("required UTC RFC3339 expiry");
            OffsetDateTime time = OffsetDateTime.parse(value);
            if (time.getOffset().getTotalSeconds() != 0 || time.getYear() == 1 && time.getDayOfYear() == 1 && time.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)) throw invalid("required UTC expiry");
        } catch (java.time.DateTimeException e) { throw invalid("required UTC RFC3339 expiry"); }
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
