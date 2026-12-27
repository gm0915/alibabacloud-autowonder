package com.aliyun.autowonder.runtimeinstance;

import java.io.IOException;
import java.nio.file.Files;
import java.util.regex.Pattern;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Public download of an integrity-verified distribution for install and managed upgrades. */
@Component
@Order(0)
public class RuntimeArtifactGateway extends OncePerRequestFilter {
    private static final String ROOT = "/api/runtime-artifacts/";
    private static final Pattern ROUTE = Pattern.compile(
            "/api/runtime-artifacts/(darwin|windows|linux)/(arm64|amd64)/(" + NpmRuntimeReleaseReader.VERSION + ")");
    private final NpmRuntimeReleaseReader releases;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RuntimeLocalPackageUpgradeService localPackages;

    public RuntimeArtifactGateway(NpmRuntimeReleaseReader releases) {
        this.releases = releases;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith(ROOT)) {
            chain.doFilter(request, response);
            return;
        }
        var route = ROUTE.matcher(path);
        if (!route.matches()) {
            response.setStatus(404);
            return;
        }
        if (request.getQueryString() != null) {
            response.setStatus(400);
            return;
        }
        boolean head = "HEAD".equals(request.getMethod());
        if (!head && !"GET".equals(request.getMethod())) {
            response.setHeader("Allow", "GET, HEAD");
            response.setStatus(405);
            return;
        }
        if (RuntimeLocalPackageUpgradeService.isLocalVersion(route.group(3))) {
            try {
                if (localPackages == null) { response.setStatus(404); return; }
                byte[] bytes = localPackages.artifact(route.group(3), route.group(1), route.group(2));
                response.setContentType("application/gzip");
                response.setHeader("X-Content-Type-Options", "nosniff");
                response.setContentLengthLong(bytes.length);
                if (!head) response.getOutputStream().write(bytes);
            } catch (IllegalArgumentException invalid) { response.setStatus(404); }
            catch (ManagedCompatibilityGate.Unavailable unavailable) { response.setStatus(503); }
            return;
        }
        try (var artifact = releases.artifact(route.group(3), route.group(1), route.group(2))) {
            response.setContentType("application/gzip");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentLengthLong(Files.size(artifact.path()));
            if (!head) Files.copy(artifact.path(), response.getOutputStream());
        } catch (IllegalArgumentException invalid) {
            response.setStatus(404);
        } catch (ManagedCompatibilityGate.Unavailable unavailable) {
            response.setStatus(503);
        }
    }
}
