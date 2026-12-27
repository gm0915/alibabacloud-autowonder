package com.aliyun.autowonder.configuration;

import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.mvc.ParameterizableViewController;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Loads browser-local development modules while retaining the platform origin. */
public class ViteDevInterceptor implements HandlerInterceptor {
    private static final String HTML_TEMPLATE = """
            <!doctype html>
            <html lang="zh-CN">
              <head>
                <meta charset="UTF-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                <title></title>
                <link rel="icon" href="data:," />
                <script type="module">
                  import RefreshRuntime from 'http://127.0.0.1:%d/@react-refresh';
                  RefreshRuntime.injectIntoGlobalHook(window);
                  window.$RefreshReg$ = () => {};
                  window.$RefreshSig$ = () => (type) => type;
                  window.__vite_plugin_react_preamble_installed__ = true;
                </script>
                <script type="module" src="http://127.0.0.1:%d/@vite/client"></script>
              </head>
              <body>
                <div id="root"></div>
                <script type="module" src="http://127.0.0.1:%d/src/main.tsx"></script>
              </body>
            </html>
            """;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!"true".equals(request.getParameter("useVite"))
                || !("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
                || !isFrontendEntry(request, handler)) {
            return true;
        }

        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        if (!"HEAD".equals(request.getMethod())) {
            int port = vitePort(request);
            response.getWriter().write(HTML_TEMPLATE.formatted(port, port, port));
        }
        return false;
    }

    private int vitePort(HttpServletRequest request) {
        String[] values = request.getParameterValues("vitePort");
        if (values != null && values.length == 1 && values[0].matches("[0-9]{1,5}")) {
            int port = Integer.parseInt(values[0]);
            if (port >= 1 && port <= 65535) return port;
        }
        return 3000;
    }

    private boolean isFrontendEntry(HttpServletRequest request, Object handler) {
        if (handler instanceof ParameterizableViewController controller) {
            String viewName = controller.getViewName();
            return "forward:/index.html".equals(viewName) || "forward:index.html".equals(viewName);
        }
        return handler instanceof ResourceHttpRequestHandler
                && (request.getContextPath() + "/index.html").equals(request.getRequestURI());
    }
}
