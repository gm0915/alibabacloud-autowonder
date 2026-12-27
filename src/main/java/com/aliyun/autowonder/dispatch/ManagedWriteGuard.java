package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.mcp.McpAccessTokenService;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionGrant;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/** Authenticated request context only. Domain callers must check inside their actual mutation transaction. */
@Component
public final class ManagedWriteGuard {
    public static final String GRANT_HEADER = "X-Autowonder-Execution-Grant";
    private static final int MAX_GRANT_BYTES = 4096;
    private static final String REQUEST_CONTEXT = ManagedWriteGuard.class.getName() + ".authenticated";
    private static final ThreadLocal<Context> CALL_CONTEXT = new ThreadLocal<>();
    private record Context(long tenantId, long dispatchId,
            ExecutionWorkerAuthFilter.WorkerPrincipal worker, ExecutionGrant grant,
            McpAccessTokenService.ManagedExecution signed) { }

    private final ExecutionFenceVerifier verifier;
    private org.springframework.transaction.support.TransactionTemplate transaction;
    @org.springframework.beans.factory.annotation.Autowired
    public void configureTransactions(org.springframework.transaction.PlatformTransactionManager manager) { transaction=new org.springframework.transaction.support.TransactionTemplate(manager); }

    public ManagedWriteGuard(ExecutionFenceVerifier verifier) { this.verifier = verifier; }

    /** Only the supplied final database publication belongs here; preparation/network stays outside. */
    public <T> T commit(long tenantId,Supplier<T> publication,ExecutionFenceVerifier.Target... targets) {
        if(transaction==null) throw new IllegalStateException("managed publication transaction unavailable");
        return transaction.execute(status->{verifyForCommit(tenantId,targets);return publication.get();});
    }
    public boolean hasContext() {
        return CALL_CONTEXT.get()!=null || RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(REQUEST_CONTEXT)!=null;
    }

    public static ExecutionGrant parseGrant(HttpServletRequest request) {
        var headers = request.getHeaders(GRANT_HEADER);
        if (headers == null || !headers.hasMoreElements()) return null;
        String value = headers.nextElement();
        if (headers.hasMoreElements() || value == null || value.getBytes(StandardCharsets.UTF_8).length > MAX_GRANT_BYTES)
            throw new SecurityException("invalid managed execution header");
        try {
            // Strict duplicate detection precedes the frozen R1 decoder (which validates canonical decimal strings).
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            var tree = mapper.readTree(value);
            if (tree == null || !tree.isObject()) throw new IllegalArgumentException();
            return (ExecutionGrant) ManagedProtocol.decode("{\"mode\":\"managed\",\"schema\":\"executionGrant/v1\",\"payload\":"
                    + tree + "}").payload();
        } catch (Exception invalid) {
            throw new SecurityException("invalid managed execution header");
        }
    }

    /** Called only after the existing Worker token authenticator succeeds. */
    public void captureDaemon(long dispatchId, ExecutionWorkerAuthFilter.WorkerPrincipal worker) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return;
        HttpServletRequest request = attributes.getRequest();
        if (worker == null) {
            request.removeAttribute(REQUEST_CONTEXT);
            return;
        }
        request.setAttribute(REQUEST_CONTEXT,
                new Context(worker.tenantId(), dispatchId, worker, parseGrant(request), null));
    }

    private static final String COMPLETED_ARTIFACT = ManagedWriteGuard.class.getName() + ".completedArtifact";
    private record CompletedArtifact(long dispatchId, ExecutionWorkerAuthFilter.WorkerPrincipal worker,
            ExecutionSourceType sourceType, long sourceId) {}

    /** Valid only on the synchronous daemon multipart path, including its normal per-file business effects. */
    public AutoCloseable completedArtifactScope(long dispatchId, ExecutionWorkerAuthFilter.WorkerPrincipal worker,
            ExecutionSourceType sourceType, long sourceId) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes))
            throw new SecurityException("artifact request required");
        var request = attributes.getRequest();
        var context = (Context) request.getAttribute(REQUEST_CONTEXT);
        if (context == null || context.dispatchId() != dispatchId || !worker.equals(context.worker())
                || request.getAttribute(COMPLETED_ARTIFACT) != null)
            throw new SecurityException("artifact worker scope mismatch");
        transaction.executeWithoutResult(status -> verifier.verifyCompletedArtifactOwner(worker, dispatchId, sourceType, sourceId));
        request.setAttribute(COMPLETED_ARTIFACT, new CompletedArtifact(dispatchId, worker, sourceType, sourceId));
        return () -> request.removeAttribute(COMPLETED_ARTIFACT);
    }

    /** Signed derivative CLI capability, authenticated by its existing purpose/TTL parser. */
    public void captureSigned(long tenant,com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution identity) {
        if(!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes))
            throw new IllegalStateException("managed delegated request context unavailable");
        attributes.getRequest().setAttribute(REQUEST_CONTEXT,new Context(tenant,identity.fence().dispatchId()==null?0:identity.fence().dispatchId().value(),null,null,identity));
    }

    /** Scope is restored even on rejection; user/personal principals never acquire execution identity. */
    public <T> T withMcp(McpAccessTokenService.Principal principal, Supplier<T> call) {
        Context previous = CALL_CONTEXT.get();
        var signed = principal == null ? null : principal.managedExecution();
        if (signed == null) CALL_CONTEXT.remove();
        else CALL_CONTEXT.set(new Context(principal.workspaceId(), signed.fence().dispatchId() == null
                ? 0 : signed.fence().dispatchId().value(), null, null, signed));
        try { return call.get(); }
        finally {
            if (previous == null) CALL_CONTEXT.remove(); else CALL_CONTEXT.set(previous);
        }
    }

    /** Explicit existing memory continuation, never an ambient tool execution permission. */
    public McpAccessTokenService.ManagedExecution verifyDispatchCommit(
            com.aliyun.autowonder.mcp.DispatchMcpTokenService.DispatchPrincipal principal, boolean continuation) {
        var identity = principal.managedExecution();
        if (identity == null) return null;
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("managed write requires its domain transaction");
        if (identity.instanceRef().tenantId().value() != principal.workspaceId()
                || identity.fence().dispatchId() == null || identity.fence().dispatchId().value() != principal.dispatchId())
            throw new SecurityException("managed continuation identity mismatch");
        verifier.lockSubjectPrefix(principal.workspaceId(), identity.fence());
        if (continuation) verifier.verifySignedContinuationForCommit(identity);
        else verifier.verifySignedForCommit(identity);
        verifier.verifyBusinessForCommit(principal.workspaceId(),identity.fence());
        return identity;
    }

    /** This method does not open a transaction or cache an endpoint authorization decision. */
    public McpAccessTokenService.ManagedExecution verifyForCommit(long tenantId, ExecutionFenceVerifier.Target... targets) {
        Context context = CALL_CONTEXT.get();
        if (context == null && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            context = (Context) attributes.getRequest().getAttribute(REQUEST_CONTEXT);
        if (context == null) return null; // Original user/background authorization remains with its domain.
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("managed write requires its domain transaction");
        if (context.tenantId() != tenantId) throw new SecurityException("managed write tenant mismatch");
        if (context.signed() != null) {
            verifier.lockSubjectPrefix(tenantId, context.signed().fence(),targets);
            verifier.verifySignedForCommit(context.signed());
            verifier.verifyBusinessForCommit(tenantId,context.signed().fence());
            return context.signed();
        } else {
            if (CALL_CONTEXT.get() == null && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                    && attributes.getRequest().getAttribute(COMPLETED_ARTIFACT) instanceof CompletedArtifact owner) {
                if (context.dispatchId() != owner.dispatchId() || !owner.worker().equals(context.worker()))
                    throw new SecurityException("artifact worker scope changed");
                verifier.verifyCompletedArtifactOwner(owner.worker(), owner.dispatchId(), owner.sourceType(), owner.sourceId(), targets);
                return null;
            }
            if (context.grant() == null || context.grant().fence().dispatchId() == null
                    || context.grant().fence().dispatchId().value() != context.dispatchId())
                throw new SecurityException("managed write proof required");
            verifier.lockSubjectPrefix(tenantId, context.grant().fence(),targets);
            var verified = verifier.verifyForCommit(context.worker(), context.grant());
            verifier.checkBeforeCommit(context.grant());
            verifier.verifyBusinessForCommit(tenantId,context.grant().fence());
            return new McpAccessTokenService.ManagedExecution(verified.instanceRef(), context.grant().fence());
        }
    }
}
