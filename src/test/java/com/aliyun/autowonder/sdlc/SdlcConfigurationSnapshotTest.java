package com.aliyun.autowonder.sdlc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SdlcConfigurationSnapshotTest {

    private SdlcDO sdlc() {
        SdlcDO s = new SdlcDO();
        s.setName("E2E流程");
        s.setDescription("desc");
        s.setWorkType("REQ");
        s.setStageTimingEnabled(true);
        s.setStatus("ENABLED");
        return s;
    }

    private SdlcStepDO step(int order, String name) {
        SdlcStepDO step = new SdlcStepDO();
        step.setStepOrder(order);
        step.setName(name);
        step.setKind("implementation");
        step.setInstructionMd("instruction");
        step.setRequired(Boolean.TRUE);
        return step;
    }

    @Test
    void serializationIsStableAndRoundTripsStepsInOrder() throws Exception {
        SdlcConfigurationSnapshot snapshot = SdlcConfigurationSnapshot.of(
                sdlc(), List.of(step(2, "code"), step(1, "plan")));

        String first = snapshot.toJson();
        assertEquals(first, snapshot.toJson());
        assertEquals(snapshot.hash(), snapshot.hash());

        SdlcConfigurationSnapshot parsed = SdlcConfigurationSnapshot.fromJson(first);
        assertEquals("E2E流程", parsed.getName());
        assertTrue(parsed.isStageTimingEnabled());
        assertEquals("ENABLED", parsed.getStatus());
        assertEquals(List.of("plan", "code"),
                parsed.orderedSteps().stream().map(SdlcConfigurationSnapshot.Step::getName).toList());
        assertEquals("implementation", parsed.getSteps().get(0).getKind());
    }

    @Test
    void nullStepListSerializesAsEmptyArray() {
        SdlcConfigurationSnapshot snapshot = SdlcConfigurationSnapshot.of(sdlc(), null);

        assertTrue(snapshot.toJson().endsWith("\"steps\":[]}"));
        assertTrue(snapshot.orderedSteps().isEmpty());
    }

    @Test
    void blankJsonIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SdlcConfigurationSnapshot.fromJson(" "));
        assertThrows(IllegalArgumentException.class, () -> SdlcConfigurationSnapshot.fromJson(null));
    }
}