package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;

class RuntimeArtifactGatewayTest {
    @Test void localUploadUsesOnlyItsVerifiedInstanceDistribution() throws Exception {
        var fixture = new RuntimeLocalPackageUpgradeServiceTest(); fixture.setup();
        fixture.service.commit(fixture.actor, 91L, fixture.request);
        var reader = mock(NpmRuntimeReleaseReader.class);
        var gateway = new RuntimeArtifactGateway(reader);
        org.springframework.test.util.ReflectionTestUtils.setField(gateway, "localPackages", fixture.service);
        for (String method : java.util.List.of("GET", "HEAD")) {
            var response = new MockHttpServletResponse();
            gateway.doFilter(new MockHttpServletRequest(method, "/api/runtime-artifacts/linux/arm64/" + fixture.version), response,
                    (req, res) -> fail("artifact route must remain isolated"));
            assertEquals(200, response.getStatus());
            assertEquals(fixture.runtime.length, response.getContentLength());
            assertArrayEquals(method.equals("GET") ? fixture.runtime : new byte[0], response.getContentAsByteArray());
        }
        var response = new MockHttpServletResponse();
        gateway.doFilter(new MockHttpServletRequest("GET", "/api/runtime-artifacts/darwin/arm64/" + fixture.version), response,
                (req, res) -> fail("wrong platform"));
        assertEquals(404, response.getStatus());
        verifyNoInteractions(reader);
    }

    @Test void exactPublicRouteServesOnlyVerifiedInnerBytesBeforeUserAuthentication() throws Exception {
        var fixture = new NpmRuntimeReleaseReaderTest();
        fixture.temp = Files.createTempDirectory("npm-gateway-test-");
        try {
            fixture.fixture();
            var gateway = new RuntimeArtifactGateway(fixture.reader);
            var request = new MockHttpServletRequest("GET", "/api/runtime-artifacts/linux/arm64/0.4.0");
            var response = new MockHttpServletResponse();
            var chained = new AtomicBoolean();
            gateway.doFilter(request, response, (req, res) -> chained.set(true));
            assertFalse(chained.get());
            assertEquals(200, response.getStatus());
            assertArrayEquals(fixture.runtime, response.getContentAsByteArray());
            assertEquals("application/gzip", response.getContentType());
            assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
            assertEquals(fixture.runtime.length, response.getContentLength());

            request = new MockHttpServletRequest("HEAD", "/api/runtime-artifacts/linux/arm64/0.4.0");
            response = new MockHttpServletResponse();
            gateway.doFilter(request, response, (req, res) -> fail("must not require login"));
            assertEquals(200, response.getStatus());
            assertEquals(0, response.getContentAsByteArray().length);
        } finally {
            try (var files = Files.list(fixture.temp)) { for (var path : files.toList()) Files.delete(path); }
            Files.delete(fixture.temp);
        }
    }

    @Test void invalidRoutesMethodsAndUrlParametersCannotTriggerDownloadsOrBypassOtherAuth() throws Exception {
        var reader = mock(NpmRuntimeReleaseReader.class);
        var gateway = new RuntimeArtifactGateway(reader);
        for (String path : java.util.List.of("/api/runtime-artifacts/linux/arm64/latest", "/api/runtime-artifacts/linux/arm64/../0.4.0",
                "/api/runtime-artifacts/linux/arm64/0.4.0/extra", "/api/runtime-artifacts/linux/x64/0.4.0")) {
            var response = new MockHttpServletResponse();
            gateway.doFilter(new MockHttpServletRequest("GET", path), response, (req, res) -> fail("invalid artifact route"));
            assertEquals(404, response.getStatus());
        }
        var request = new MockHttpServletRequest("GET", "/api/runtime-artifacts/linux/arm64/0.4.0");
        request.setQueryString("url=https://evil.example");
        var response = new MockHttpServletResponse();
        gateway.doFilter(request, response, (req, res) -> fail("unexpected chain"));
        assertEquals(400, response.getStatus());
        response = new MockHttpServletResponse();
        gateway.doFilter(new MockHttpServletRequest("POST", "/api/runtime-artifacts/linux/arm64/0.4.0"), response,
                (req, res) -> fail("unexpected chain"));
        assertEquals(405, response.getStatus());
        var chained = new AtomicBoolean();
        gateway.doFilter(new MockHttpServletRequest("GET", "/api/runtime-instances"), new MockHttpServletResponse(),
                (req, res) -> chained.set(true));
        assertTrue(chained.get());
        verifyNoInteractions(reader);
    }

    @Test void failuresExposeNoArchiveBytes() throws Exception {
        var reader = mock(NpmRuntimeReleaseReader.class);
        var gateway = new RuntimeArtifactGateway(reader);
        for (RuntimeException failure : java.util.List.of(new IllegalArgumentException("invalid signature"),
                new ManagedCompatibilityGate.Unavailable("upstream unavailable"))) {
            doThrow(failure).when(reader).artifact("0.4.0", "linux", "arm64");
            var response = new MockHttpServletResponse();
            gateway.doFilter(new MockHttpServletRequest("GET", "/api/runtime-artifacts/linux/arm64/0.4.0"), response,
                    (req, res) -> fail("unexpected chain"));
            assertTrue(response.getStatus() >= 400);
            assertEquals(0, response.getContentAsByteArray().length);
        }
    }

    @Test void exactPrereleaseVersionsUseTheSameArtifactRoute() throws Exception {
        var reader=mock(NpmRuntimeReleaseReader.class);
        when(reader.artifact("0.4.1-rc.1+build.2","linux","arm64"))
                .thenThrow(new ManagedCompatibilityGate.Unavailable("fixture unavailable"));
        var response=new MockHttpServletResponse();
        new RuntimeArtifactGateway(reader).doFilter(new MockHttpServletRequest("GET","/api/runtime-artifacts/linux/arm64/0.4.1-rc.1+build.2"),response,
                (req,res)->fail("public artifact route"));
        assertEquals(503,response.getStatus());
        verify(reader).artifact("0.4.1-rc.1+build.2","linux","arm64");
    }
}
