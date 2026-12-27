package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.filter.BizLoggerFilter;
import com.aliyun.autowonder.log.BizLog;
import org.slf4j.MDC;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.DispatcherType;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.function.Supplier;

/** Keep the existing HTTP result contract without occupying a servlet thread during a Chief turn. */
public final class ChiefHttpRequests implements AutoCloseable {
    private static final String CONTEXT = ChiefHttpRequests.class.getName() + ".context";
    private static final String RESTORE = ChiefHttpRequests.class.getName() + ".restore";
    private static final long REQUEST_TIMEOUT_MILLIS = 150_000L;
    private final AsyncTaskExecutor executor;
    private final Runnable shutdown;

    public ChiefHttpRequests(AsyncTaskExecutor executor) {
        this(executor, () -> {});
    }

    ChiefHttpRequests(AsyncTaskExecutor executor, Runnable shutdown) {
        this.executor = executor;
        this.shutdown = shutdown;
    }

    @Override public void close() { shutdown.run(); }

    public <T> WebAsyncTask<Result<T>> defer(Supplier<T> action) {
        Snapshot snapshot = Snapshot.capture();
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            attributes.getRequest().setAttribute(CONTEXT, snapshot);
        }
        WebAsyncTask<Result<T>> task = new WebAsyncTask<>(REQUEST_TIMEOUT_MILLIS, executor, () -> {
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            AutoWonderContext.destroy();
            snapshot.apply(AutoWonderContext.get());
            try {
                return Result.ok(action.get());
            } finally {
                AutoWonderContext.destroy();
                restoreMdc(previousMdc);
            }
        });
        task.onTimeout(() -> {
            throw BizException.keyed(ErrorCode.CONFLICT, "approval.error.chief_request_timeout", new Object[0],
                    "Chief HTTP request exceeded its budget");
        });
        return task;
    }

    /** No credentials, mutable access decisions, request objects or locale ThreadLocals enter the worker. */
    private record Snapshot(long userId, long workspaceId, String requestId, String traceId,
                            String operation, Boolean debug) {
        static Snapshot capture() {
            AutoWonderContext current = AutoWonderContext.get();
            if (current.getUserId() == null) throw new BizException(ErrorCode.UNAUTHORIZED);
            if (current.getCurrentWorkspaceId() == null) throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER);
            return new Snapshot(current.getUserId(), current.getCurrentWorkspaceId(), current.getRequestId(),
                    current.getTraceId(), current.getOperation(), current.getDebug());
        }

        void apply(AutoWonderContext target) {
            target.setUserId(userId);
            target.setCurrentWorkspaceId(workspaceId);
            target.setRequestId(requestId);
            target.setTraceId(traceId);
            target.setOperation(operation);
            if (debug != null) target.setDebug(debug.toString());
            if (requestId != null) MDC.put(BizLoggerFilter.REQUEST_ID_KEY, requestId);
            if (operation != null) MDC.put(BizLoggerFilter.OPERATION, operation);
        }
    }

    private record Restore(AutoWonderContext context, Map<String, String> mdc) {}

    /** MVC renders failures on the resumed request, using the normal advice, locale and HTTP status. */
    public static final class ResponseContextInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            if (request.getDispatcherType() == DispatcherType.ASYNC
                    && request.getAttribute(CONTEXT) instanceof Snapshot snapshot) {
                request.setAttribute(RESTORE, new Restore(AutoWonderContext.get(), MDC.getCopyOfContextMap()));
                AutoWonderContext.destroy();
                snapshot.apply(AutoWonderContext.get());
                if (request.getAttribute(BizLoggerFilter.BIZ_LOG_ATTRIBUTE) instanceof BizLog log) {
                    AutoWonderContext.get().setBizLog(log);
                }
            }
            return true;
        }

        @Override
        public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                    Object handler, Exception error) {
            if (request.getAttribute(RESTORE) instanceof Restore previous) {
                AutoWonderContext.setContext(previous.context());
                restoreMdc(previous.mdc());
                request.removeAttribute(RESTORE);
            }
        }
    }

    private static void restoreMdc(Map<String, String> previous) {
        if (previous == null) MDC.clear();
        else MDC.setContextMap(previous);
    }
}
