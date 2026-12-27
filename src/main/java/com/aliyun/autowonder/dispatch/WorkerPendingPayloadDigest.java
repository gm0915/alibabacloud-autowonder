package com.aliyun.autowonder.dispatch;

import java.util.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.io.*;

/** Private delivery proof only. The existing business payloadHash/result decision is unchanged. */
public final class WorkerPendingPayloadDigest {
    private WorkerPendingPayloadDigest() {}
    public static String digest(Map<String,?> frame) {
        var payload=new HashMap<String,Object>();
        for(String key:List.of("success","resultSummary","error","failureCategory","failureScope","retryable","workflowChanged","workflowPlan","handoff","checkpointSeq","checkpointSha256"))
            if(frame.get(key)!=null)payload.put(key,frame.get(key));
        return digestTree("aw-worker-pending-payload/v1\0",payload);
    }
    public static String conversationDigest(Map<String,?> frame) {
        var payload=new HashMap<String,Object>(frame);
        for(String key:List.of("executionGrant","resultOriginCapsule","storageHandoffReceipt"))payload.remove(key);
        return digestTree("aw-worker-pending-conversation/v1\0",payload);
    }
    public static String taskReceiptDigest(Map<String,?> frame) {
        if(!Set.of("TASK_PAUSED","TASK_PAUSE_FAILED").contains(frame.get("type")) || frame.containsKey("executionGrant"))throw new SecurityException("non-action task receipt required");
        var payload=new HashMap<String,Object>(frame);payload.remove("resultOriginCapsule");payload.remove("storageHandoffReceipt");
        return digestTree("aw-worker-pending-task-receipt/v1\0",payload);
    }
    public static String publicationMetadataDigest(Map<String,?> metadata) {
        return digestTree("aw-worker-pending-publication-metadata/v1\0",metadata);
    }
    private static String digestTree(String domain,Object payload) {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            try(var out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),digest))) {
                out.write(domain.getBytes(StandardCharsets.US_ASCII));encode(out,payload);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch(IOException|NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
    private static void length(DataOutputStream out,char tag,int length) throws IOException {
        out.writeByte(tag);out.write(Integer.toString(length).getBytes(StandardCharsets.US_ASCII));out.writeByte(':');
    }
    private static void encode(DataOutputStream out,Object value) throws IOException {
        if(value==null){out.writeByte('N');return;}
        if(value instanceof Boolean b){out.writeByte(b?'T':'F');return;}
        if(value instanceof String string){var bytes=string.getBytes(StandardCharsets.UTF_8);length(out,'S',bytes.length);out.write(bytes);return;}
        if(value instanceof Map<?,?> map) {
            var keys=new ArrayList<String>();for(var key:map.keySet()){if(!(key instanceof String))throw new IllegalArgumentException("invalid pending payload key");keys.add((String)key);}
            keys.sort((a,b)->Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8)));
            length(out,'O',keys.size());for(var key:keys){encode(out,key);encode(out,map.get(key));}return;
        }
        if(value instanceof List<?> list){length(out,'A',list.size());for(var item:list)encode(out,item);return;}
        if(value instanceof Byte||value instanceof Short||value instanceof Integer||value instanceof Long||value instanceof BigInteger) {
            var bytes=new BigInteger(value.toString()).toString().getBytes(StandardCharsets.US_ASCII);length(out,'I',bytes.length);out.write(bytes);return;
        }
        if(value instanceof Float||value instanceof Double) {
            double number=((Number)value).doubleValue();if(!Double.isFinite(number))throw new IllegalArgumentException("nonfinite pending payload");
            out.writeByte('D');out.writeLong(Double.doubleToRawLongBits(number));return;
        }
        throw new IllegalArgumentException("unsupported pending payload value");
    }
}
