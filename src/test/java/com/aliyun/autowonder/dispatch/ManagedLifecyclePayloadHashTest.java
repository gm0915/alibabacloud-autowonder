package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ManagedLifecyclePayloadHashTest {
    @Test void privateTransportDigestMatchesActualGoWireGoldensWithoutChangingBusinessDigest() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var cases=mapper.readTree(getClass().getResourceAsStream("/worker-transition/transition-payload-v1.json"));
        for(var item:cases) {
            var frame=JSON.parseManagedWorkerFrame(item.path("frame").toString());
            assertEquals(item.path("transportPayloadDigest").asText(),WorkerPendingPayloadDigest.digest(frame),item.path("name").asText());
            String before=WorkerPendingPayloadDigest.digest(frame);frame.put("storageHandoffReceipt","worker:transport-only");
            assertEquals(before,WorkerPendingPayloadDigest.digest(frame));frame.put("success",!frame.getBooleanValue("success"));assertNotEquals(before,WorkerPendingPayloadDigest.digest(frame));
        }
    }
    @Test void fullConversationTransportDigestMatchesActualGoWireGoldens() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var cases=mapper.readTree(getClass().getResourceAsStream("/worker-transition/transition-conversation-v1.json"));
        for(var item:cases) {
            var frame=JSON.parseManagedWorkerFrame(item.path("frame").toString());
            assertEquals(item.path("transportPayloadDigest").asText(),WorkerPendingPayloadDigest.conversationDigest(frame),item.path("name").asText());
            String before=WorkerPendingPayloadDigest.conversationDigest(frame);frame.put("storageHandoffReceipt","worker:transport-only");
            assertEquals(before,WorkerPendingPayloadDigest.conversationDigest(frame));frame.put("status","tampered");assertNotEquals(before,WorkerPendingPayloadDigest.conversationDigest(frame));
        }
    }
    @Test void taskAndPublicationDomainsMatchActualGoWireAndRejectTampering() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        for(String name:List.of("transition-task-receipt-v1.json","transition-publication-metadata-v1.json")) {
            for(var item:mapper.readTree(getClass().getResourceAsStream("/worker-transition/"+name))) {
                var frame=JSON.parseManagedWorkerFrame(item.path("frame").toString());
                boolean task=name.startsWith("transition-task");
                String digest=task?WorkerPendingPayloadDigest.taskReceiptDigest(frame):WorkerPendingPayloadDigest.publicationMetadataDigest(frame);
                assertEquals(item.path("transportPayloadDigest").asText(),digest,item.path("name").asText());
                if(task) {
                    frame.put("storageHandoffReceipt","worker:changed-transport");assertEquals(digest,WorkerPendingPayloadDigest.taskReceiptDigest(frame));
                    frame.put("executionGrant",Map.of("injected",true));assertThrows(SecurityException.class,()->WorkerPendingPayloadDigest.taskReceiptDigest(frame));frame.remove("executionGrant");
                    frame.put("error","changed original receipt");assertNotEquals(digest,WorkerPendingPayloadDigest.taskReceiptDigest(frame));
                } else {frame.put("path","artifacts/output/changed");assertNotEquals(digest,WorkerPendingPayloadDigest.publicationMetadataDigest(frame));}
            }
        }
    }
    @Test void originalBusinessHashIsUnchangedByReceiptTransportAndPinsCrossLanguageGolden() throws Exception {
        var frame=JSON.parseObject("""
            {"type":"TASK_RESULT","dispatchId":"30","resultId":"result-original","success":true,"resultSummary":"done <node> & 中文","retryable":false,"checkpointSeq":1791530186795428001,"workflowPlan":{"z":[3,{"b":"x&y","a":false}],"a":"first"},"error":null,"resultOriginCapsule":"awro1.GOLDEN_NOT_A_REAL_PROOF"}
            """);
        assertEquals("305afb7a5d528a0a09bf78e51bdd098bda5b9e575cd1401637929cf5aa74bb19",DispatchResultCoordinator.payloadHash(frame));
        frame.put("storageHandoffReceipt","worker:accepted");assertEquals("305afb7a5d528a0a09bf78e51bdd098bda5b9e575cd1401637929cf5aa74bb19",DispatchResultCoordinator.payloadHash(frame));

    }
}
