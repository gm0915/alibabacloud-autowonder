package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.workspace.WorkspaceDao;

import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.*;

import javax.servlet.*;
import javax.servlet.http.*;

/** Fail-closed, exact machine routes. User JWTs and Worker tokens are never machine identities. */
public class RuntimeMachineAuthFilter extends OncePerRequestFilter {
    public static final String PRINCIPAL = RuntimeMachineAuthFilter.class.getName() + ".principal";
    public static final String ROOT = "/api/runtime-control/v1";
    private final RuntimeInstanceService service;
    private final WorkspaceDao workspaces;

    public RuntimeMachineAuthFilter(RuntimeInstanceService service, WorkspaceDao workspaces) {
        this.service = service;
        this.workspaces = workspaces;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().equals(ROOT)
                && !request.getRequestURI().startsWith(ROOT + "/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var previous = org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        org.springframework.context.i18n.LocaleContextHolder.setLocale(
                com.aliyun.autowonder.common.i18n.SystemMessages.resolveAcceptLanguage(
                        request.getHeader("Accept-Language")),
                false);
        try {
            filterMachine(request, response, chain);
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previous, false);
        }
    }

    private void filterMachine(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(ROOT.length());
        String route = request.getMethod() + " " + path;
        Scope allowed =
                switch (route) {
                    case "POST /register", "POST /enrollment" -> Scope.REGISTRATION;
                    case "GET /bootstrap" -> Scope.BOOTSTRAP;
                    case "GET /desired",
                            "GET /client-maintenance",
                            "POST /client-maintenance/upgrade",
                            "GET /status",
                            "POST /credentials/prepare",
                            "POST /credentials/activate",
                            "POST /adopt",
                            "POST /disconnect",
                            "POST /inventory",
                            "POST /credentials/rotate",
                            "POST /operations",
                            "POST /operations/phase",
                            "POST /operations/commit",
                            "GET /operations/active",
                            "POST /operations/commit-proof",
                            "POST /operations/stop-proof",
                            "POST /bindings/handoff",
                            "POST /operations/failure",
                            "POST /operations/workers/prepare",
                            "POST /admissions/prepared",
                            "POST /executions/paused-checkpoint-url",
                            "POST /executions/stop-receipts" ->
                            Scope.MANAGER;
                    default -> null;
                };
        boolean repairRelease = request.getMethod().equals("GET") && path.matches("/releases/[0-9a-f]{64}");
        if (allowed == null && repairRelease) allowed = Scope.BOOTSTRAP;
        if (allowed == null
                && request.getMethod().equals("GET")
                && path.matches("/bindings/[1-9][0-9]{0,18}/authorization"))
            allowed = Scope.MANAGER;
        if (allowed == null) {
            failure(response, 404);
            return;
        }
        boolean recovery =
                route.equals("POST /credentials/prepare")
                        || route.equals("POST /credentials/activate");
        if (recovery || route.equals("GET /status") || route.equals("GET /client-maintenance") || path.startsWith("/releases/"))
            response.setHeader("Cache-Control", "no-store");
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            failure(response, 401, ErrorCode.MACHINE_AUTH_INVALID);
            return;
        }
        InstanceAuth auth;
        try {
            auth =
                    route.equals("POST /credentials/activate")
                            ? service.authenticateActivation(header.substring(7))
                            : (route.equals("POST /enrollment") || route.equals("POST /register"))
                                    ? service.authenticateInitial(header.substring(7))
                                    : service.authenticate(header.substring(7));
        } catch (ManagedCompatibilityGate.Unavailable e) {
            failure(response, 503);
            return;
        } catch (SecurityException | IllegalArgumentException e) {
            failure(response, 401, ErrorCode.MACHINE_AUTH_INVALID);
            return;
        }
        // The installed Manager revalidates an exact platform manifest before staging.
        // This read shares Bootstrap's instance-bound digest checks, not its other routes.
        boolean managerRepair = repairRelease && auth.scope() == Scope.MANAGER;
        if ((!managerRepair && auth.scope() != allowed) || workspaces.countUsable(auth.workspaceId()) == 0) {
            failure(response, 403, ErrorCode.MACHINE_AUTH_INVALID);
            return;
        }
        if (recovery
                || route.equals("POST /enrollment")
                || route.equals("POST /disconnect")
                || route.startsWith("POST /operations/")
                || route.equals("POST /admissions/prepared")
                || route.equals("POST /executions/paused-checkpoint-url")
                || route.equals("POST /executions/stop-receipts")) {
            request =
                    com.aliyun.autowonder.dispatch.ExecutionRequestBody.bounded(request, response,
                            route.startsWith("POST /operations/")?4*1024*1024:route.equals("POST /enrollment")?1024*1024:16384);
            if (request == null) return;
        }
        request.setAttribute(PRINCIPAL, auth);
        try {
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(PRINCIPAL);
        }
    }

    private void failure(HttpServletResponse response, int status) throws IOException {
        failure(response, status, ErrorCode.UNAUTHORIZED);
    }

    private void failure(HttpServletResponse response, int status, ErrorCode errorCode) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(JSON.toJSONString(Result.fail(errorCode)));
    }
}
