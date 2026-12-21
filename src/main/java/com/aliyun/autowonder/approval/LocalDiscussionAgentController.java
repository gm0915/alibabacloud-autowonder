package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.function.Supplier;
import static com.aliyun.autowonder.approval.LocalDiscussionAgentService.*;

/** No session routes here. Both methods require the scoped bearer and recheck live permissions. */
@RestController
@RequestMapping("/api/cli/discussions/{key}/messages")
public class LocalDiscussionAgentController {
    private final LocalDiscussionAgentService agents;

    public LocalDiscussionAgentController(LocalDiscussionAgentService agents) {
        this.agents = agents;
    }

    @GetMapping
    public ResponseEntity<Result<Page>> read(@PathVariable("key") String key,
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestParam(name = "afterId", required = false) Long afterId) {
        return respond(() -> agents.read(key, authorization, afterId));
    }

    @PostMapping
    public ResponseEntity<Result<Line>> post(@PathVariable("key") String key,
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestBody Post message) {
        return respond(() -> agents.post(key, authorization, message));
    }

    private <T> ResponseEntity<Result<T>> respond(Supplier<T> action) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(action.get()));
        } catch (BizException failure) {
            String code = failure.getCode();
            int status = ErrorCode.UNAUTHORIZED.getCode().equals(code) ? 401
                    : ErrorCode.RATE_LIMITED.getCode().equals(code) ? 429
                    : ErrorCode.PARAM_INVALID.getCode().equals(code) ? 400
                    : ErrorCode.CONFLICT.getCode().equals(code) ? 409 : 403;
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Result.fail(failure));
        }
    }
}
