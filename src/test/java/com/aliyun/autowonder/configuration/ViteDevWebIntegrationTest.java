package com.aliyun.autowonder.configuration;

import com.aliyun.autowonder.audit.WebAuditInterceptor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpMethod;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/** Real servlet routing and forwarding, without connecting to business databases. */
class ViteDevWebIntegrationTest {
    private static AnnotationConfigServletWebServerApplicationContext context;
    private static TestRestTemplate http;

    @BeforeAll
    static void startServer() {
        context = new AnnotationConfigServletWebServerApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("vite-test",
                Map.of("server.address", "127.0.0.1", "server.port", "0")));
        context.register(TestApp.class);
        context.refresh();
        http = new TestRestTemplate(new RestTemplateBuilder()
                .rootUri("http://127.0.0.1:" + context.getWebServer().getPort()));
    }

    @AfterAll
    static void stopServer() {
        if (context != null) context.close();
    }

    @Test
    void rootIndexAndDeepLinksUseLocalViteOnlyWhenRequested() {
        for (String path : new String[]{"/", "/index.html", "/login", "/workitems/123", "/workitems/123/prd"}) {
            var dev = http.getForEntity(path + "?useVite=true&tab=design", String.class);
            assertEquals(200, dev.getStatusCodeValue(), path);
            assertEquals("no-store", dev.getHeaders().getCacheControl(), path);
            assertTrue(dev.getBody().contains("http://127.0.0.1:3000/src/main.tsx"), path);
            for (String query : new String[]{"", "?useVite=false"}) {
                var normal = http.getForEntity(path + query, String.class);
                assertEquals(200, normal.getStatusCodeValue(), path);
                assertTrue(normal.getBody().contains("packaged-frontend-fixture"), path);
                assertFalse(normal.getBody().contains("@vite/client"), path);
            }
        }
    }

    @Test
    void customPortIsUsedOnRealSpaRoutesAndCannotEnableDevModeAlone() {
        for (String path : new String[]{"/", "/index.html", "/agents"}) {
            var dev = http.getForEntity(path + "?useVite=true&vitePort=3178", String.class);
            assertEquals(200, dev.getStatusCodeValue());
            assertTrue(dev.getBody().contains("http://127.0.0.1:3178/src/main.tsx"));
            assertFalse(dev.getBody().contains("127.0.0.1:3000/"));
            assertTrue(http.getForObject(path + "?vitePort=3178", String.class)
                    .contains("packaged-frontend-fixture"));
        }
        assertTrue(http.getForObject("/agents?useVite=true&vitePort=65536", String.class)
                .contains("http://127.0.0.1:3000/src/main.tsx"));
    }

    @Test
    void apiAndAssetsKeepTheirOwnResponses() {
        assertEquals("api-origin-ok", http.getForObject("/api/vite-test-origin?useVite=true", String.class));
        assertEquals("asset-fixture\n", http.getForObject("/vite-test-asset.txt?useVite=true", String.class));
    }

    @Test
    void headKeepsDevHeadersWithoutBody() {
        var response = http.exchange("/index.html?useVite=true", HttpMethod.HEAD, null, String.class);
        assertEquals(200, response.getStatusCodeValue());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertNull(response.getBody());
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class})
    @Import(WebMvcConfig.class)
    static class TestApp {
        @Bean
        WebAuditInterceptor audit() throws Exception {
            var audit = mock(WebAuditInterceptor.class);
            when(audit.preHandle(any(), any(), any())).thenReturn(true);
            return audit;
        }

        @Bean
        OriginApi originApi() {
            return new OriginApi();
        }
    }

    @RestController
    static class OriginApi {
        @GetMapping("/api/vite-test-origin")
        String origin() {
            return "api-origin-ok";
        }
    }

}
