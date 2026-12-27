package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.executor.dto.CreateExecutorRequest;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Set;

/** Cloud binding wire validation only; shared DTO and local mapper policies remain unchanged. */
public class ManagedBindingExecutorDeserializer extends JsonDeserializer<CreateExecutorRequest> {
    private static final Set<String> QCA_FIELDS = Set.of(
            "name", "clientKind", "memoryMode", "maxConcurrentDispatches", "model");

    @Override
    public CreateExecutorRequest deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        var codec = parser.getCodec();
        JsonNode executor = context.readTree(parser);
        if (executor.isObject() && "QODER_CLOUD_AGENT".equals(executor.path("clientKind").textValue())) {
            var fields = executor.fieldNames();
            while (fields.hasNext()) {
                if (!QCA_FIELDS.contains(fields.next())) {
                    // Neither field names nor values are safe diagnostics: either may contain credentials.
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "runtime.qca.config_invalid", null,
                            "Invalid managed QCA configuration");
                }
            }
        }
        // The annotation is property-local, so this uses the normal DTO deserializer without recursion.
        return codec.treeToValue(executor, CreateExecutorRequest.class);
    }
}
