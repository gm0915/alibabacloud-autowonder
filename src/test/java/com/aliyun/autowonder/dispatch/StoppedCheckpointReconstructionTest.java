package com.aliyun.autowonder.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class StoppedCheckpointReconstructionTest {
    static DispatchDO owner() {
        var row=new DispatchDO();row.setId(55L);row.setTenantId(100L);row.setWorkitemId(200L);row.setAgentId(400L);
        row.setExecutorId(9L);row.setExecutionEpoch(7L);row.setOwnerWorkerGeneration(2L);row.setAttempt(1);return row;
    }
    static Map<String,Object> workflow(){return Map.of("sdlcId","77","steps",List.of(Map.of("id","300"),Map.of("id","301")));}
    static String sha(byte[] raw)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));}
    static byte[] archive(String mutation)throws Exception {
        var json=new ObjectMapper();var entries=new LinkedHashMap<String,byte[]>();
        var fence=new LinkedHashMap<String,Object>(Map.of("executorId","9","workerGeneration","2","executionEpoch","7","dispatchId","55","attempt","1"));
        var meta=new LinkedHashMap<String,Object>(Map.of("schemaVersion","autowonder.runtimeCheckpoint.lightweight.v1","checkpointSeq",7L,
                "dispatchId","55","provider","qca","sessionId","native-session","runtimeId",StoppedCheckpointReconstruction.RUNTIME,"activeStepId","301"));
        var progress=new LinkedHashMap<String,Object>(Map.of("sdlcId","77","currentStepId","301","steps",List.of(
                Map.of("id","300","state","completed"),Map.of("id","301","state","paused"))));
        if(mutation.equals("source"))meta.put("dispatchId","56");
        if(mutation.equals("session"))meta.put("sessionId","foreign");
        if(mutation.equals("fence"))fence.put("workerGeneration","999");
        if(mutation.equals("fake-completed"))progress.put("steps",List.of(Map.of("id","301","state","completed")));
        var record=new LinkedHashMap<String,Object>(Map.of("fence",fence,"submitted",true,"sourceClosed",!mutation.equals("unclosed"),
                "status","completed","operation",Map.of("operationId","original-message"),"session",Map.of("sessionId","native-session")));
        entries.put("checkpoint.json",json.writeValueAsBytes(meta));entries.put("state/sdlc-progress.json",json.writeValueAsBytes(progress));
        if(!mutation.equals("missing-source"))entries.put("state/provider-operations/"+"a".repeat(64)+".json",json.writeValueAsBytes(Map.of("records",Map.of("original",record))));
        entries.put("state/qca/operation-"+"b".repeat(64)+".json",json.writeValueAsBytes(Map.of("key","open:original:session","spec",Map.of("executionFence",fence),
                "session",Map.of("sessionId","native-session"),"provision",Map.of("sessionId","native-session"))));
        if(mutation.equals("path"))entries.put("state/../outside",new byte[]{1});
        var out=new ByteArrayOutputStream();try(var tar=new TarArchiveOutputStream(new GZIPOutputStream(out))) {
            for(var e:entries.entrySet()) {var header=new TarArchiveEntry(e.getKey());header.setSize(e.getValue().length);tar.putArchiveEntry(header);tar.write(e.getValue());tar.closeArchiveEntry();}
            if(mutation.equals("duplicate")){var h=new TarArchiveEntry("checkpoint.json");h.setSize(1);tar.putArchiveEntry(h);tar.write(1);tar.closeArchiveEntry();}
            if(mutation.equals("symlink")){var h=new TarArchiveEntry("state/link",TarConstants.LF_SYMLINK);h.setLinkName("/etc/passwd");tar.putArchiveEntry(h);tar.closeArchiveEntry();}
        }return out.toByteArray();
    }
    @Test void validatesANewReconstructionWithoutPretendingItIsThePurgedReceipt()throws Exception {
        var raw=archive("");var value=StoppedCheckpointReconstruction.validate(raw,sha(raw),owner(),"native-session",workflow(),Set.of("300"));
        assertEquals(7,value.sequence());assertEquals("301",value.step());
    }
    @Test void rejectsForeignOpenSourcesFabricatedProgressAndHostileArchives()throws Exception {
        for(String change:List.of("source","session","fence","fake-completed","unclosed","missing-source","path","duplicate","symlink")) {
            var raw=archive(change);assertThrows(IllegalArgumentException.class,()->StoppedCheckpointReconstruction.validate(raw,sha(raw),owner(),"native-session",workflow(),Set.of("300")),change);
        }
        var raw=archive("");assertThrows(IllegalArgumentException.class,()->StoppedCheckpointReconstruction.validate(raw,"0".repeat(64),owner(),"native-session",workflow(),Set.of("300")));
        assertThrows(IllegalArgumentException.class,()->StoppedCheckpointReconstruction.validate(new byte[StoppedCheckpointReconstruction.MAX_BYTES+1],"0".repeat(64),owner(),"native-session",workflow(),Set.of("300")));
    }
}
