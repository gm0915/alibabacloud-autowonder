package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.servlet.*;
import javax.servlet.http.*;
import java.io.IOException;
import java.util.Set;

/** Separate Worker business principal; never extends the Manager machine-route allowlist. */
public final class ExecutionWorkerAuthFilter extends OncePerRequestFilter {
    public static final String ROOT = "/api/runtime-execution/v1";
    public static final String PRINCIPAL = ExecutionWorkerAuthFilter.class.getName() + ".principal";
    private static final Set<String> ROUTES = Set.of("POST /claim", "POST /renew", "POST /verify", "POST /transfer",
            "POST /native-transport/admit", "POST /native-transport/renew", "POST /recovery/prepare", "POST /continuations");
    public record WorkerPrincipal(long tenantId, long executorId, long instanceId, long generation, String tokenRef) {
        @Override public String toString() { return "WorkerPrincipal[REDACTED]"; }
    }
    private final ExecutorDao executors;
    private final TokenService tokens;
    private final WorkspaceDao workspaces;
    private final ManagedCompatibilityGate gate;
    public ExecutionWorkerAuthFilter(ExecutorDao executors, TokenService tokens, WorkspaceDao workspaces,
                                     ManagedCompatibilityGate gate) {
        this.executors = executors; this.tokens = tokens; this.workspaces = workspaces; this.gate = gate;
    }
    public static boolean exactRoute(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.startsWith(ROOT + "/") && ROUTES.contains(request.getMethod() + " " + uri.substring(ROOT.length()));
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().equals(ROOT) && !request.getRequestURI().startsWith(ROOT + "/");
    }
    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!exactRoute(req)) { res.setStatus(404); return; }
        String header = req.getHeader("Authorization");
        String id = req.getHeader("X-Executor-Id");
        if (header == null || !header.startsWith("Bearer ") || header.length() > 8192
                || id == null || !id.matches("[1-9][0-9]{0,18}")) { res.setStatus(401); return; }
        WorkerPrincipal principal;
        try {
            var row = executors.findById(Long.parseLong(id));
            boolean retiredReadback = false;
            if (row == null && req.getRequestURI().equals(ROOT + "/continuations")) {
                row = executors.findDeletedQcaForCancellation(Long.parseLong(id));
                retiredReadback = row != null && Integer.valueOf(1).equals(row.getIsDeleted())
                        && "qca".equals(row.getProviderId());
            }
            if (row == null || (row.getIsDeleted() != null && row.getIsDeleted() != 0 && !retiredReadback)
                    || !tokens.validate(row.getTokenRef(), header.substring(7))) { res.setStatus(401); return; }
            gate.requireMode(row.getManagementMode());
            if (!"managed".equals(row.getManagementMode()) || row.getRuntimeInstanceId() == null
                    || row.getWorkerGeneration() == null || workspaces.countUsable(row.getTenantId()) == 0) {
                res.setStatus(403); return;
            }
            principal = new WorkerPrincipal(row.getTenantId(), row.getId(), row.getRuntimeInstanceId(),
                    row.getWorkerGeneration(), row.getTokenRef());
        } catch (ManagedCompatibilityGate.Unavailable unavailable) { res.setStatus(503); return;
        } catch (SecurityException | IllegalArgumentException invalid) { res.setStatus(401); return; }
        req=ExecutionRequestBody.bounded(req,res); if(req==null) return;
        req.setAttribute(PRINCIPAL, principal);
        try { chain.doFilter(req, res); } finally { req.removeAttribute(PRINCIPAL); }
    }
}
