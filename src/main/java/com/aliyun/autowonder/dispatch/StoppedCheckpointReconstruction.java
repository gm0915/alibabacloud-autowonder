package com.aliyun.autowonder.dispatch;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Explicit operator reconstruction, never a claim that a purged checkpoint was recovered byte-for-byte. */
final class StoppedCheckpointReconstruction {
    static final int MAX_BYTES = 1024 * 1024;
    static final String RUNTIME = "operator-stopped-source-snapshot";
    record Validated(long sequence, String session, String step, String sha256) {}

    static Validated validate(byte[] archive, String expectedSha, DispatchDO source, String session,
            Map<String,Object> workflow, Set<String> completed) {
        try {
            require(archive != null && archive.length > 0 && archive.length <= MAX_BYTES
                    && expectedSha != null && expectedSha.matches("[a-f0-9]{64}")
                    && expectedSha.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive)))
                    && session != null && !session.isBlank());
            var json = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            Map<String,byte[]> entries = new HashMap<>(); long total=0;
            try (var tar = new TarArchiveInputStream(new GZIPInputStream(new ByteArrayInputStream(archive)))) {
                for (var entry=tar.getNextTarEntry();entry!=null;entry=tar.getNextTarEntry()) {
                    String name=entry.getName(); long size=entry.getSize();
                    require(entry.isFile() && !entry.isLink() && !entry.isSymbolicLink() && size>=0 && size<=8*1024*1024
                            && name.length()<1024 && !name.startsWith("/") && !name.contains("\\") && !name.contains("\0")
                            && Arrays.stream(name.split("/",-1)).noneMatch(p->p.isEmpty()||p.equals(".")||p.equals(".."))
                            && (name.equals("checkpoint.json")||name.equals("publication-payload-map.json")||name.startsWith("state/")||name.startsWith("artifacts/")||name.startsWith("payloads/"))
                            && !name.contains("qca-task-recovery") && !name.contains(".qca-recovery-source-")
                            && entries.size()<512 && (total+=size)<=32*1024*1024);
                    byte[] raw=tar.readNBytes((int)size);require(raw.length==size && entries.putIfAbsent(name,raw)==null);
                }
            }
            JsonNode meta=read(json,entries,"checkpoint.json"),progress=read(json,entries,"state/sdlc-progress.json");
            require(meta.path("schemaVersion").asText().equals("autowonder.runtimeCheckpoint.lightweight.v1")
                    && meta.path("dispatchId").asText().equals(source.getId().toString())
                    && meta.path("provider").asText().equals("qca") && meta.path("sessionId").asText().equals(session)
                    && meta.path("runtimeId").asText().equals(RUNTIME) && meta.path("checkpointSeq").canConvertToLong()
                    && meta.path("checkpointSeq").asLong()>0 && progress.path("sdlcId").asText().equals(String.valueOf(workflow.get("sdlcId"))));
            String active=meta.path("activeStepId").asText();
            require(!active.isBlank() && active.equals(progress.path("currentStepId").asText()));
            var allowed=new HashSet<String>(); var flow=json.valueToTree(workflow);
            for(var step:flow.path("steps"))allowed.add(step.path("id").asText());
            require(allowed.contains(active)); var observed=new HashSet<String>();
            for(var step:progress.path("steps")) {
                String id=step.path("id").asText();require(allowed.contains(id));
                if(step.path("state").asText().equals("completed")) observed.add(id);
            }
            require(observed.equals(completed) && !observed.contains(active));
            int sources=0,opens=0;
            for(var entry:entries.entrySet()) {
                String name=entry.getKey();
                if(name.matches("state/provider-operations/[a-f0-9]{64}\\.json")) {
                    var document=json.readTree(entry.getValue());
                    require(document.path("records").isObject()&&document.path("records").size()==1);
                    for(var record:document.path("records")) {
                        require(fence(record.path("fence"),source)&&record.path("submitted").asBoolean()&&record.path("sourceClosed").asBoolean()
                                && Set.of("completed","failed").contains(record.path("status").asText())
                                && Set.of("","confirmed").contains(record.path("cancel").asText())&&record.path("operation").isObject());
                        String id=record.path("session").path("sessionId").asText();require(id.isEmpty()||id.equals(session));sources++;
                    }
                }
                if(name.matches("state/qca/operation-[a-f0-9]{64}\\.json")) {
                    var record=json.readTree(entry.getValue());
                    require(fence(record.path("spec").path("executionFence"),source)&&!record.path("unknownToolOutcome").asBoolean()
                            && record.path("routingScopes").size()==0 && record.path("maintenanceScopes").size()==0);
                    if(record.path("provision").isObject()) {
                        require(record.path("provision").path("cleanup").isMissingNode()
                                && record.path("session").path("sessionId").asText().equals(session));opens++;
                    } else if(!record.path("key").asText().startsWith("dispatch-open:")) require(record.path("stopped").asBoolean());
                }
            }
            require(sources>0&&opens==1);
            return new Validated(meta.path("checkpointSeq").asLong(),session,active,expectedSha);
        } catch (Exception invalid) {
            throw new IllegalArgumentException("invalid stopped-source reconstruction; no checkpoint or execution changed", invalid);
        }
    }
    private static JsonNode read(ObjectMapper json,Map<String,byte[]> entries,String name)throws Exception {
        require(entries.containsKey(name));return json.readTree(entries.get(name));
    }
    private static boolean fence(JsonNode node,DispatchDO source) {
        return node.path("executorId").asText().equals(source.getExecutorId().toString())
                && node.path("workerGeneration").asText().equals(source.getOwnerWorkerGeneration().toString())
                && node.path("executionEpoch").asText().equals(source.getExecutionEpoch().toString())
                && node.path("dispatchId").asText().equals(source.getId().toString())
                && node.path("attempt").asText().equals(source.getAttempt().toString()) && !node.hasNonNull("conversationTurnId");
    }
    private static void require(boolean value) {if(!value)throw new IllegalArgumentException("stopped-source snapshot validation failed");}
}
