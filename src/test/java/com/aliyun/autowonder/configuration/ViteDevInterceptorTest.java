package com.aliyun.autowonder.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.ParameterizableViewController;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

import static org.junit.jupiter.api.Assertions.*;

class ViteDevInterceptorTest {
    private final ViteDevInterceptor interceptor = new ViteDevInterceptor();

    @Test
    void explicitlySelectedSpaEntryLoadsLocalModulesAndReactRefresh() throws Exception {
        var request = new MockHttpServletRequest("GET", "/workitems/123");
        request.setParameter("useVite", "true");
        var handler = new ParameterizableViewController();
        handler.setViewName("forward:/index.html");
        var response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, handler));
        assertEquals("text/html;charset=UTF-8", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        String html = response.getContentAsString();
        assertTrue(html.contains("http://127.0.0.1:3000/src/main.tsx"));
        assertTrue(html.contains("http://127.0.0.1:3000/@vite/client"));
        assertTrue(html.contains("__vite_plugin_react_preamble_installed__ = true"));
        assertTrue(html.contains("id=\"root\""));
        assertFalse(html.contains("<base"), "API 和导航必须继续相对于当前后端域名解析");
    }

    @Test
    void ordinaryAndDisabledRequestsKeepPackagedFrontend() throws Exception {
        for (String value : new String[]{null, "false", "", "TRUE", "http://evil.example"}) {
            var request = new MockHttpServletRequest("GET", "/index.html");
            request.setParameter("vitePort", "3178");
            if (value != null) request.setParameter("useVite", value);
            var response = new MockHttpServletResponse();
            assertTrue(interceptor.preHandle(request, response, new ResourceHttpRequestHandler()));
            assertEquals("", response.getContentAsString());
        }
    }

    @Test
    void selectedPortAppliesToAllDevelopmentModules() throws Exception {
        for (String port : new String[]{"1", "3178", "65535", "03178"}) {
            var request = new MockHttpServletRequest("GET", "/index.html");
            request.setParameter("useVite", "true");
            request.setParameter("vitePort", port);
            var response = new MockHttpServletResponse();
            assertFalse(interceptor.preHandle(request, response, new ResourceHttpRequestHandler()));
            String origin = "http://127.0.0.1:" + Integer.parseInt(port);
            String html = response.getContentAsString();
            for (String entry : new String[]{"/@react-refresh", "/@vite/client", "/src/main.tsx"}) {
                assertTrue(html.contains(origin + entry), port + entry);
            }
            assertFalse(html.contains("127.0.0.1:3000/"));
        }
    }

    @Test
    void invalidAndRepeatedPortsFallBackWithoutReflectingInput() throws Exception {
        for (String[] values : new String[][]{{""}, {"0"}, {"65536"}, {"999999999999"},
                {"-1"}, {"+3178"}, {" 3178"}, {"3.178"}, {"3178/path"},
                {"3178';alert(1)//"}, {"3178", "5173"}}) {
            var request = new MockHttpServletRequest("GET", "/index.html");
            request.setParameter("useVite", "true");
            request.setParameter("vitePort", values);
            var response = new MockHttpServletResponse();
            assertFalse(interceptor.preHandle(request, response, new ResourceHttpRequestHandler()));
            assertTrue(response.getContentAsString().contains("http://127.0.0.1:3000/src/main.tsx"));
            assertFalse(response.getContentAsString().contains("alert(1)"));
        }
    }

    @Test
    void apiAssetsAndOtherControllersAreNotReplaced() throws Exception {
        for (String path : new String[]{"/api/workitems", "/assets/app.js", "/design-preview/binding/", "/other.html"}) {
            var request = new MockHttpServletRequest("GET", path);
            request.setParameter("useVite", "true");
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new ResourceHttpRequestHandler()));
            assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new Object()));
        }
    }

    @Test
    void headReturnsHeadersWithoutHtmlAndPostIsUnchanged() throws Exception {
        var request = new MockHttpServletRequest("HEAD", "/index.html");
        request.setParameter("useVite", "true");
        var response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new ResourceHttpRequestHandler()));
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals("", response.getContentAsString());
        request.setMethod("POST");
        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(), new ResourceHttpRequestHandler()));
    }

    @Test
    void welcomePageAndServletContextForwardAreSupported() throws Exception {
        var request = new MockHttpServletRequest("GET", "/");
        request.setParameter("useVite", "true");
        var welcome = new ParameterizableViewController();
        welcome.setViewName("forward:index.html");
        assertFalse(interceptor.preHandle(request, new MockHttpServletResponse(), welcome));
        request.setContextPath("/aw");
        request.setRequestURI("/aw/index.html");
        assertFalse(interceptor.preHandle(request, new MockHttpServletResponse(), new ResourceHttpRequestHandler()));
    }
}
