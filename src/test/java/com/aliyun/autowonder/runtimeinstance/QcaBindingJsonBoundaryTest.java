package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.configuration.JacksonConfig;
import com.aliyun.autowonder.executor.ExecutorLaunchConfigService;
import com.aliyun.autowonder.executor.dto.CreateExecutorRequest;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QcaBindingJsonBoundaryTest {
    private static final String PAT = "synthetic-boundary-pat";
    private static final String NATIVE_VALUE = "synthetic-private-native-value";
    private static final String LOCAL = """
            {"name":"local","clientKind":"QODER_CLI","memoryMode":"platform",
             "maxConcurrentDispatches":5,"model":"auto","reasoningEffort":"high","contextWindow":"260000"}
            """;
    private static final String QCA = """
            {"name":"cloud","clientKind":"QODER_CLOUD_AGENT","memoryMode":"platform",
             "maxConcurrentDispatches":5,"model":"auto"}
            """;

    private static ObjectMapper mvcMapper() {
        return new JacksonConfig().objectMapper(Jackson2ObjectMapperBuilder.json()
                .featuresToDisable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
    }

    private static String binding(ObjectMapper mapper, String executor) throws Exception {
        return "{\"requestId\":\"stable\",\"agentId\":8,\"executor\":" + executor
                + ",\"providerPat\":" + mapper.writeValueAsString(PAT) + "}";
    }

    @Test void defaultStrictSharedDtoRejectsUnknownLocalField() throws Exception {
        var mapper = new ObjectMapper();
        var local = (ObjectNode) mapper.readTree(LOCAL);
        local.put("workspaceRoot", NATIVE_VALUE);
        assertThrows(UnrecognizedPropertyException.class,
                () -> mapper.readValue(local.toString(), CreateExecutorRequest.class));
    }

    @Test void mvcSharedDtoStillIgnoresUnknownLocalFieldWithoutChangingValues() throws Exception {
        var mapper = mvcMapper();
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
        var local = (ObjectNode) mapper.readTree(LOCAL);
        local.put("workspaceRoot", NATIVE_VALUE);
        var request = mapper.readValue(local.toString(), CreateExecutorRequest.class);
        assertEquals(mapper.readTree(LOCAL), mapper.valueToTree(request));
    }

    @Test void localBindingPreservesIncomingMapperUnknownFieldPolicy() throws Exception {
        for (var mapper : List.of(new ObjectMapper(), mvcMapper())) {
            var local = (ObjectNode) mapper.readTree(LOCAL);
            local.put("workspaceRoot", NATIVE_VALUE);
            var wire = binding(mapper, local.toString());
            if (mapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)) {
                assertThrows(UnrecognizedPropertyException.class,
                        () -> mapper.readValue(wire, RuntimeManagementService.CreateBinding.class));
            } else {
                var request = mapper.readValue(wire, RuntimeManagementService.CreateBinding.class);
                assertEquals(mapper.readTree(LOCAL), mapper.valueToTree(request.executor()));
            }
        }
    }

    @Test void localBindingPreservesIncomingMapperTypedMappingSemantics() throws Exception {
        var mapper = mvcMapper().disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        var local = (ObjectNode) mapper.readTree(LOCAL);
        local.put("maxConcurrentDispatches", 2.5);
        assertThrows(JsonMappingException.class,
                () -> mapper.treeToValue(local, CreateExecutorRequest.class));
        var wire = binding(mapper, local.toString());
        assertThrows(JsonMappingException.class,
                () -> mapper.readValue(wire, RuntimeManagementService.CreateBinding.class));
        local.put("maxConcurrentDispatches", "5");
        var request = mapper.readValue(binding(mapper, local.toString()), RuntimeManagementService.CreateBinding.class);
        assertEquals(mapper.valueToTree(mapper.treeToValue(local, CreateExecutorRequest.class)),
                mapper.valueToTree(request.executor()));
    }

    @Test void managedQcaUnknownFieldsAreRejectedSafelyEvenByMvcMapper() throws Exception {
        for (var mapper : List.of(new ObjectMapper(), mvcMapper())) {
            for (String field : List.of("workspaceRoot", "tools", "providerPat", "pat", "reasoningEffort",
                    "contextWindow", PAT)) {
                var executor = (ObjectNode) mapper.readTree(QCA);
                executor.put(field, NATIVE_VALUE);
                var wire = binding(mapper, executor.toString());
                var error = assertThrows(JsonMappingException.class,
                        () -> mapper.readValue(wire, RuntimeManagementService.CreateBinding.class), field);
                BizException keyed = null;
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    assertFalse(cause.toString().contains(NATIVE_VALUE));
                    assertFalse(cause.toString().contains(PAT));
                    if (cause instanceof BizException value) keyed = value;
                }
                assertNotNull(keyed);
                assertEquals("runtime.qca.config_invalid", keyed.getMessageKey());
                assertEquals(0, keyed.getMessageArgs().length);
            }
        }
    }

    @Test void managedQcaNativeKeysAreRejectedEvenWhenNull() throws Exception {
        var mapper = mvcMapper();
        for (String field : List.of("workspaceRoot", "reasoningEffort", "contextWindow")) {
            var executor = (ObjectNode) mapper.readTree(QCA);
            executor.putNull(field);
            var wire = binding(mapper, executor.toString());
            assertThrows(JsonMappingException.class,
                    () -> mapper.readValue(wire, RuntimeManagementService.CreateBinding.class));
        }
    }

    @Test void supportedQcaPayloadAcceptsPatButKeepsItWriteOnlyAndDiagnosticsRedacted() throws Exception {
        for (var mapper : List.of(new ObjectMapper(), mvcMapper())) {
            var request = mapper.readValue(binding(mapper, QCA), RuntimeManagementService.CreateBinding.class);
            assertEquals(PAT, request.providerPat());
            assertEquals(mapper.valueToTree(mapper.readValue(QCA, CreateExecutorRequest.class)),
                    mapper.valueToTree(request.executor()));
            assertDoesNotThrow(() -> ExecutorLaunchConfigService.resolveManagedQca(request.executor()));
            var serialized = mapper.valueToTree(request);
            assertFalse(serialized.has("providerPat"));
            assertFalse(serialized.toString().contains(PAT));
            assertEquals("CreateBinding[REDACTED]", request.toString());
        }
    }

    @Test void environmentSelectionIsAnOptionalRootStringNotAnExecutorField() throws Exception {
        var mapper = mvcMapper();
        var data = (ObjectNode) mapper.readTree(binding(mapper, QCA)); data.put("providerEnvironmentId", "env-selected");
        var request = mapper.treeToValue(data, RuntimeManagementService.CreateBinding.class);
        assertEquals("env-selected", mapper.valueToTree(request).path("providerEnvironmentId").asText());
        assertFalse(mapper.valueToTree(request).toString().contains(PAT));
        ((ObjectNode) data.get("executor")).put("providerEnvironmentId", "env-selected");
        assertThrows(JsonMappingException.class, () -> mapper.treeToValue(data, RuntimeManagementService.CreateBinding.class));
    }
    @Test void borrowedSessionResourcesBelongOnlyAtBindingRoot() throws Exception {
        var mapper = mvcMapper();
        var data=(ObjectNode)mapper.readTree(binding(mapper,QCA));
        data.put("providerTunnelId","tnl-intranet").putArray("providerVaultIds").add("vault-bootstrap");
        var request=mapper.treeToValue(data,RuntimeManagementService.CreateBinding.class);
        assertEquals("tnl-intranet",request.providerTunnelId());assertEquals(List.of("vault-bootstrap"),request.providerVaultIds());
        assertThrows(UnsupportedOperationException.class,()->request.providerVaultIds().add("foreign"));
        for (String field : List.of("providerTunnelId","providerVaultIds")) {
            var nested=data.deepCopy();((ObjectNode)nested.get("executor")).set(field,data.get(field));
            assertThrows(JsonMappingException.class,()->mapper.treeToValue(nested,RuntimeManagementService.CreateBinding.class));
        }
        assertFalse(mapper.valueToTree(request).toString().contains(PAT));
    }
    @Test void endpointSelectionLivesOutsideTheSharedExecutorDtoAndNeverSerializesThePat() throws Exception {
        for (var mapper : List.of(new ObjectMapper(), mvcMapper())) {
            var wire = (ObjectNode) mapper.readTree(binding(mapper, QCA));
            wire.put("providerRegion", "custom").put("providerEndpoint", "https://qca.example.com/gateway");
            var request = mapper.treeToValue(wire, RuntimeManagementService.CreateBinding.class);
            assertEquals("custom", request.providerRegion());
            assertEquals("https://qca.example.com/gateway", request.providerEndpoint());
            assertEquals("https://qca.example.com/gateway/api/v1/cloud", QcaBindingService.endpoint(request.providerRegion(), request.providerEndpoint()).apiBaseURL());
            assertEquals(mapper.valueToTree(mapper.readValue(QCA, CreateExecutorRequest.class)), mapper.valueToTree(request.executor()));
            assertFalse(mapper.valueToTree(request).toString().contains(PAT));
        }
    }
    @Test void strictTrailingTokenPolicyStillAcceptsNestedExecutorAndRejectsTrailingRootData() throws Exception {
        var mapper = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        for (String executor : List.of(LOCAL, QCA)) {
            var wire = binding(mapper, executor);
            assertEquals(PAT, mapper.readValue(wire, RuntimeManagementService.CreateBinding.class).providerPat());
            assertThrows(JsonMappingException.class,
                    () -> mapper.readValue(wire + " {}", RuntimeManagementService.CreateBinding.class));
        }
    }

    @Test void malformedExecutorShapesAndKnownFieldTypesStillFail() throws Exception {
        for (var mapper : List.of(new ObjectMapper(), mvcMapper())) {
            for (String executor : List.of("[]", "[{}]", "false", "12", "\"not-an-object\"",
                    "{\"clientKind\":\"QODER_CLOUD_AGENT\",\"maxConcurrentDispatches\":\"not-an-int\"}")) {
                var wire = binding(mapper, executor);
                assertThrows(JsonMappingException.class,
                        () -> mapper.readValue(wire, RuntimeManagementService.CreateBinding.class));
            }
            assertNull(mapper.readValue(binding(mapper, "null"), RuntimeManagementService.CreateBinding.class).executor());
            assertNull(mapper.readValue("{\"requestId\":\"stable\",\"agentId\":8}",
                    RuntimeManagementService.CreateBinding.class).executor());
        }
    }

    @Test void noncanonicalCloudKindUsesNormalLocalMappingButManagedValidationStillRejectsIt() throws Exception {
        var mapper = mvcMapper();
        for (String kind : List.of("qoder_cloud_agent", " QODER_CLOUD_AGENT ", "QODER_CLI")) {
            var executor = (ObjectNode) mapper.readTree(LOCAL);
            executor.put("clientKind", kind).put("workspaceRoot", NATIVE_VALUE);
            var request = mapper.readValue(binding(mapper, executor.toString()), RuntimeManagementService.CreateBinding.class);
            assertEquals(mapper.valueToTree(mapper.treeToValue(executor, CreateExecutorRequest.class)),
                    mapper.valueToTree(request.executor()));
            assertThrows(BizException.class, () -> ExecutorLaunchConfigService.resolveManagedQca(request.executor()));
        }
    }

    @Test void internalManagedDtoStillRejectsExplicitReasoningAndContext() throws Exception {
        var mapper = new ObjectMapper();
        var reasoning = mapper.readValue(QCA, CreateExecutorRequest.class);
        reasoning.setReasoningEffort("high");
        assertThrows(BizException.class, () -> ExecutorLaunchConfigService.resolveManagedQca(reasoning));
        var context = mapper.readValue(QCA, CreateExecutorRequest.class);
        context.setContextWindow("260000");
        assertThrows(BizException.class, () -> ExecutorLaunchConfigService.resolveManagedQca(context));
    }
}
