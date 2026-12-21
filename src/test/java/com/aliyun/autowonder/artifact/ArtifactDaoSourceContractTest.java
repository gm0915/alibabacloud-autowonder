package com.aliyun.autowonder.artifact;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


class ArtifactDaoSourceContractTest {

    @Test
    void sourceQueriesAndDeletesAreTenantAndOwnerScoped() throws Exception {
        String xml = normalizedXml();

        assertTrue(xml.contains("id=\"listBySource\""));
        assertTrue(statement(xml, "select", "listBySource").contains(
                "tenant_id = #{tenantId} AND source_type = #{sourceType} AND workitem_id = #{sourceId}"));
        assertTrue(xml.contains("id=\"findBySourceAndId\""));
        assertTrue(xml.contains("id=\"deleteBySourceAndId\""));
        assertTrue(statement(xml, "select", "listByWorkitem").contains(
                "source_type = 'WORKITEM' AND workitem_id = #{workitemId}"));
        assertTrue(statement(xml, "delete", "deleteById").contains("source_type = 'WORKITEM'"));
        String legacyFind = statement(xml, "select", "findWorkitemByTenantAndId");
        assertTrue(legacyFind.contains("tenant_id = #{tenantId}"));
        assertTrue(legacyFind.contains("source_type = 'WORKITEM'"));
        assertTrue(legacyFind.contains("id = #{id}"));
    }

    @Test
    void insertExplicitlyPersistsNonNullSourceType() throws Exception {
        String xml = normalizedXml();

        assertTrue(xml.contains("INSERT INTO artifact (tenant_id, source_type, workitem_id"));
        assertTrue(xml.contains("VALUES (#{tenantId}, #{sourceType}, #{workitemId}"));
        assertTrue(new ArtifactDO().getSourceType().equals("WORKITEM"));
    }

    @Test
    void externalShareStatementsAreTenantWorkitemAndExposureScoped() throws Exception {
        String xml = normalizedXml();

        String mark = statement(xml, "update", "markExternalExposedChecked");
        assertTrue(mark.contains("tenant_id = #{tenantId} AND workitem_id = #{workitemId} AND id = #{id}"));
        assertTrue(mark.contains("external_share_ref = #{externalShareRef}"));
        // 快照只在首次暴露写入，重复暴露不得覆盖既有快照
        assertTrue(mark.contains("external_share_ref IS NULL"));
        for (String id : new String[]{"listExternalExposed", "findExternalExposed"}) {
            String query = statement(xml, "select", id);
            assertTrue(query.contains("tenant_id = #{tenantId}"));
            assertTrue(query.contains("workitem_id = #{workitemId}"));
            assertTrue(query.contains("external_exposed = 1"), id + " must filter exposed artifacts only");
        }
    }

    @Test
    void legacyShareEntryPointPreservesArgumentsAndUpdateCount() {
        var checkedCalls = new java.util.ArrayList<java.util.List<Object>>();
        ArtifactDao dao = shareDao(checkedCalls);
        String legacyRef = "artifact-bucket/workitems/20001/report.pdf";

        assertEquals(1, dao.markExternalExposed(10001L, 20001L, 30001L, legacyRef));
        assertEquals(java.util.List.of(java.util.List.of(10001L, 20001L, 30001L, legacyRef)), checkedCalls);
    }

    @Test
    void privateManagedRequirementCannotReachShareUpdate() {
        var checkedCalls = new java.util.ArrayList<java.util.List<Object>>();
        ArtifactDao dao = shareDao(checkedCalls);
        String privateRef = "artifact-bucket/managed-requirements/v1/10001/private-input";

        assertThrows(SecurityException.class,
                () -> dao.markExternalExposed(10001L, 20001L, 30001L, privateRef));
        assertTrue(checkedCalls.isEmpty(), "private reference must not reach mapped SQL");
    }

    private ArtifactDao shareDao(java.util.List<java.util.List<Object>> checkedCalls) {
        return (ArtifactDao) java.lang.reflect.Proxy.newProxyInstance(
                ArtifactDao.class.getClassLoader(), new Class<?>[]{ArtifactDao.class},
                (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    if (method.getName().equals("markExternalExposedChecked")) {
                        checkedCalls.add(java.util.List.of(args));
                        return 1;
                    }
                    throw new AssertionError("Unexpected mapper call: " + method.getName());
                });
    }

    private String normalizedXml() throws Exception {
        return Files.readString(Path.of("src/main/resources/mapping/ArtifactDao.xml"))
                .replaceAll("\\s+", " ");
    }

    private String statement(String xml, String tag, String id) {
        int start = xml.indexOf("<" + tag + " id=\"" + id + "\"");
        assertTrue(start >= 0, "Missing mapper statement " + id);
        int end = xml.indexOf("</" + tag + ">", start);
        assertTrue(end > start, "Unclosed mapper statement " + id);
        return xml.substring(start, end);
    }
}
