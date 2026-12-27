package com.aliyun.autowonder.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeTransportProtocolTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void canonicalFixtureAndDistinctPurposeSealAllIdentityAndTimeFields() throws Exception {
        var fixture=json.readTree(getClass().getResourceAsStream("/native-transport/v1.json"));
        var ref=json.treeToValue(fixture.path("claims").path("nativeLifetimeRef"),NativeTransportProtocol.NativeLifetimeRef.class);
        var clock=Clock.fixed(Instant.parse("2026-11-13T00:00:00Z"),ZoneOffset.UTC);
        var signer=new ManagedExecutionGrant(new byte[32],clock);
        var permit=signer.issueNativeTransport(ref);
        assertEquals(fixture.path("canonicalClaims").asText(),new String(java.util.Base64.getUrlDecoder().decode(permit.identitySeal().split("\\.")[1]),java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(fixture.path("identitySeal").asText(),permit.identitySeal());
        assertEquals(ref,signer.verifyNativeTransportIdentity(ref,permit.identitySeal()));
        for(var iterator=json.valueToTree(ref).fields();iterator.hasNext();) {
            var field=iterator.next();
            var changed=json.valueToTree(ref).deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode)changed).put(field.getKey(),"mutated");
            assertThrows(Exception.class,()->signer.verifyNativeTransportIdentity(json.treeToValue(changed,NativeTransportProtocol.NativeLifetimeRef.class),permit.identitySeal()),field.getKey());
        }
        var later=new ManagedExecutionGrant(new byte[32],Clock.offset(clock,Duration.ofDays(1)));
        assertEquals(ref,later.verifyNativeTransportIdentity(ref,permit.identitySeal()),"expired seal is identity evidence only");
        assertThrows(SecurityException.class,()->signer.verifyNativeTransportIdentity(ref,permit.identitySeal().replace("awnt1.","awex1.")));
        assertThrows(SecurityException.class,()->signer.verify(new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionGrant(null,permit.expiresAt(),permit.identitySeal())));
    }
    @Test void everyNestedIdentityLeafAndSignedPurposeAndTimesAreBound() throws Exception {
        var fixture=json.readTree(getClass().getResourceAsStream("/native-transport/v1.json"));
        var node=fixture.path("claims").path("nativeLifetimeRef");
        var ref=json.treeToValue(node,NativeTransportProtocol.NativeLifetimeRef.class);
        var signer=new ManagedExecutionGrant(new byte[32],Clock.systemUTC());
        String seal=signer.issueNativeTransport(ref).identitySeal();
        String[] parts=seal.split("\\.");
        assertThrows(SecurityException.class,()->signer.verifyNativeTransportIdentity(ref,parts[0]+"."+parts[1]+"."+"A".repeat(43)),"signature byte tamper");
        assertThrows(SecurityException.class,()->signer.verifyNativeTransportIdentity(ref,parts[0]+"."+parts[1]+"A."+parts[2]),"payload byte tamper");
        byte[] otherKey=new byte[32];java.util.Arrays.fill(otherKey,(byte)7);
        var foreignSigner=new ManagedExecutionGrant(otherKey,Clock.systemUTC());
        assertThrows(SecurityException.class,()->foreignSigner.verifyNativeTransportIdentity(ref,seal),"foreign signing key");

        var paths=new java.util.ArrayList<String>();leaves(node,"",paths);
        for(String path:paths) {
            var changed=node.deepCopy();int at=path.lastIndexOf('/');var parent=changed.at(path.substring(0,at));String field=path.substring(at+1);
            String value=changed.at(path).asText();String replacement=value.matches("[0-9]+")?Long.toString(Long.parseLong(value)+1):value.startsWith("sha256:")?"sha256:"+"f".repeat(64):value+"-changed";
            if(parent.isArray()) ((com.fasterxml.jackson.databind.node.ArrayNode)parent).set(Integer.parseInt(field),json.getNodeFactory().textNode(replacement));
            else ((com.fasterxml.jackson.databind.node.ObjectNode)parent).put(field,replacement);
            assertThrows(Exception.class,()->signer.verifyNativeTransportIdentity(json.treeToValue(changed,NativeTransportProtocol.NativeLifetimeRef.class),seal),path);
        }
        var canonical=new ObjectMapper().configure(com.fasterxml.jackson.databind.MapperFeature.SORT_PROPERTIES_ALPHABETICALLY,true);
        for(String field:java.util.List.of("schema","purpose","issuedAt","expiresAt")) {
            var claims=(com.fasterxml.jackson.databind.node.ObjectNode)fixture.path("claims").deepCopy();claims.put(field,"changed");
            String body=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(canonical.writeValueAsBytes(new java.util.TreeMap<>(json.convertValue(claims,java.util.Map.class))));
            String message="awnt1."+body;var mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec(new byte[32],"HmacSHA256"));
            String wrong=message+"."+java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
            assertThrows(SecurityException.class,()->signer.verifyNativeTransportIdentity(ref,wrong),field);
        }
        assertThrows(IllegalArgumentException.class,()->com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed(NativeTransportProtocol.SCHEMA,ref));
        assertThrows(SecurityException.class,()->signer.verifyResultOrigin(seal));
        var tokens=org.mockito.Mockito.mock(com.aliyun.autowonder.mcp.McpAccessTokenDao.class);
        var mcp=new com.aliyun.autowonder.mcp.McpAccessTokenService(tokens);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->mcp.authenticateBearer("Bearer "+seal));
        org.mockito.Mockito.verifyNoInteractions(tokens);

    }
    static void leaves(com.fasterxml.jackson.databind.JsonNode node,String path,java.util.List<String> paths) {
        if(node.isObject()) {var fields=node.fields();while(fields.hasNext()){var field=fields.next();leaves(field.getValue(),path+"/"+field.getKey(),paths);}}
        else if(node.isArray()) {for(int i=0;i<node.size();i++)leaves(node.get(i),path+"/"+i,paths);}
        else paths.add(path);
    }

}
