package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.storage.InMemoryObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ManagedRequirementStagingTest {

    @Test
    void preparePathStreamsDigestAndKeepsKeyRule() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class)))
                .thenReturn(java.util.List.of("tenant_id,oss_ref"));
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(5000L);
        InMemoryObjectStorage storage = new InMemoryObjectStorage();
        OssProperties properties = new OssProperties();
        properties.setArtifactBucket("artifact-bucket");
        ManagedRequirementStaging staging = new ManagedRequirementStaging(
                jdbc, storage, properties, mock(PlatformTransactionManager.class), true);
        Path temp = Files.createTempFile("managed-staging-", ".tmp");
        byte[] payload = "hello managed".getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(temp, payload);
            ArtifactOwnerRef owner = new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 11L);

            var prepared = staging.prepare(7L, owner, temp, payload.length);

            String digest = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(payload));
            assertTrue(prepared.object().getOssRef().startsWith(
                    "artifact-bucket/" + ManagedRequirementStaging.PREFIX + "7/WORKITEM/11/3605000/"));
            assertTrue(prepared.object().getOssRef().endsWith("/" + digest));
            assertEquals(payload.length, prepared.object().getSize());
            assertArrayEquals(payload, storage.get(prepared.object().getOssRef()));
            assertDoesNotThrow(() -> staging.verifyAttach(prepared, 7L, owner));
            assertThrows(SecurityException.class, () -> staging.verifyAttach(prepared, 7L,
                    new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, 12L)));
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
