package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class ManagedProtocolTest {
    private final ObjectMapper json = new ObjectMapper();
    private byte[] fixture() throws Exception {
        try (var in = getClass().getResourceAsStream("/runtime-managed/v1.json")) { return in.readAllBytes(); }
    }
    @Test void frozenGoFixtureParsesAndSerializesEverySchema() throws Exception {
        assertEquals("7f899ea637fc18361770b788486a1281ea0df11930fd6db6de60f00898338f66",
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(fixture())));
        JsonNode examples = json.readTree(fixture());
        assertEquals(15, examples.size());
        for (JsonNode example : examples) {
            var decoded = ManagedProtocol.decode(example.toString());
            assertEquals(ManagedProtocol.Mode.MANAGED, decoded.mode());
            assertEquals(example, json.readTree(ManagedProtocol.encode(decoded)));
            assertNotNull(decoded.payload());
        }
    }
    @Test void decimalIsStringEvenWhenConstructedFromJavaLong() throws Exception {
        var fence = new ManagedProtocol.ExecutionFence(ManagedProtocol.Decimal.of(Long.MAX_VALUE),
            ManagedProtocol.Decimal.of(2), ManagedProtocol.Decimal.of(3),
            ManagedProtocol.Decimal.of(9007199254740993L), null, ManagedProtocol.Decimal.of(1));
        var frame = ManagedProtocol.managed("executionFence/v1", fence);
        JsonNode node = json.readTree(ManagedProtocol.encode(frame)).get("payload");
        assertEquals("9223372036854775807", node.get("executorId").textValue());
        assertEquals("9007199254740993", node.get("dispatchId").textValue());
    }
    @Test void legacyBytesAndNumericEncodingRemainUntouched() {
        for (String legacy : new String[]{" { \"id\":9007199254740993, \"extra\":true } ",
                "{\"mode\":\"legacy\",\"id\":42}"}) {
            assertEquals(legacy, ManagedProtocol.encode(ManagedProtocol.decode(legacy)));
            assertEquals(ManagedProtocol.Mode.LEGACY, ManagedProtocol.decode(legacy).mode());
        }
    }
    @Test void explicitBadModesAndMandatorySchemasReject() {
        for (String mode : new String[]{"null", "\"\"", "3", "true", "[]", "{}", "\"future\""})
            assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode("{\"mode\":" + mode + "}"));
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode("null"));
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode("[]"));
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(
            "{\"mode\":\"managed\",\"schema\":\"future/v1\",\"payload\":{}}"));
    }
    @Test void requiredFieldsAndDecimalFormsRejectAndUnknownOptionalFieldsSurvive() throws Exception {
        for (JsonNode example : json.readTree(fixture())) {
            ObjectNode changed = example.deepCopy();
            ((ObjectNode) changed.get("payload")).put("futureOptional", true);
            assertDoesNotThrow(() -> ManagedProtocol.decode(changed.toString()));
            String schema = example.get("schema").textValue();
            var fields = example.get("payload").fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (field.equals("active") || field.equals("lastGood") || field.equals("pending") || field.equals("nextPageToken")) continue;
                ObjectNode missing = example.deepCopy();
                ((ObjectNode) missing.get("payload")).remove(field);
                assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(missing.toString()), schema + ":" + field);
            }
        }
        JsonNode base = json.readTree(fixture()).get(0);
        for (String invalid : new String[]{"0", "-1", "+1", "01", "1e2", "9223372036854775808", ""}) {
            ObjectNode bad = base.deepCopy(); ((ObjectNode) bad.get("payload")).put("runtimeInstanceId", invalid);
            assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(bad.toString()));
        }
        for (JsonNode invalid : new JsonNode[]{json.readTree("null"), json.readTree("9007199254740993")}) {
            ObjectNode bad = base.deepCopy(); ((ObjectNode) bad.get("payload")).set("runtimeInstanceId", invalid);
            assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(bad.toString()));
        }
    }
    @Test void fencesRemainIndependentAndWorkerIdentityMustMatch() throws Exception {
        JsonNode examples = json.readTree(fixture());
        ObjectNode fence = (ObjectNode) examples.get(2).deepCopy();
        ((ObjectNode)fence.get("payload")).put("conversationTurnId", "9");
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(fence.toString()));
        for (JsonNode example : examples) {
            if (example.get("schema").textValue().equals("processRegistrationGrant/v1")) {
                ObjectNode bad = example.deepCopy(); ((ObjectNode)bad.get("payload").get("workerIdentity")).put("generation", "999");
                assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(bad.toString()));
            }
            if (example.get("schema").textValue().equals("executionGrant/v1")) {
                ObjectNode bad = example.deepCopy(); ((ObjectNode)bad.get("payload")).put("expiresAt", "2026-11-11T10:00:00+08:00");
                assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(bad.toString()));
                ObjectNode optional = example.deepCopy(); ((ObjectNode)optional.get("payload")).put("managerEpoch", "999");
                assertDoesNotThrow(() -> ManagedProtocol.decode(optional.toString()));
            }
        }
    }
    @Test void trailingTokensCoercedStringsAndMalformedExpiryReject() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode("{} {}"));
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode("{\"schema\":12}"));
        for (JsonNode example : json.readTree(fixture())) {
            if (example.get("schema").textValue().equals("executionGrant/v1")) {
                for (String invalid : new String[]{"2026-11-11T10:00Z", "not-time", "0001-01-01T00:00:00Z"}) {
                    ObjectNode changed=example.deepCopy(); ((ObjectNode)changed.get("payload")).put("expiresAt",invalid);
                    assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(changed.toString()));
                }
            }
        }
        ObjectNode stringField=json.readTree(fixture()).get(0).deepCopy();
        ((ObjectNode)stringField.get("payload")).put("installationId",42);
        assertThrows(IllegalArgumentException.class, () -> ManagedProtocol.decode(stringField.toString()));
    }
}
