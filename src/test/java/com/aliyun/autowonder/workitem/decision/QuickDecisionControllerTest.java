package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.auth.jwt.TokenPayload;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class QuickDecisionControllerTest {

    private final QuickDecisionService service = mock(QuickDecisionService.class);
    private final JwtService jwt = mock(JwtService.class);
    private final QuickDecisionController controller = new QuickDecisionController(service, jwt);

    @BeforeEach
    void setUp() {
        AutoWonderContext context = AutoWonderContext.get();
        context.setCurrentWorkspaceId(10015L);
        context.setUserId(9001L);
        AutoWonderContext.setContext(context);
        when(jwt.parse("good-token")).thenReturn(new TokenPayload(9001L, 10015L, "jti-1"));
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void declaresExplicitAccessActionsMatchingLocaleResources() {
        RequireWorkspaceAccess type = AnnotatedElementUtils.findMergedAnnotation(QuickDecisionController.class, RequireWorkspaceAccess.class);
        assertNotNull(type);
        assertEquals("查看执行等待", type.action());
        assertEquals("access.action.view_execution_waits", type.actionKey());
        assertEquals(WorkspaceAccessLevel.READ_ONLY, type.value());

        RequireWorkspaceAccess act = AnnotatedElementUtils.findMergedAnnotation(
                java.util.Arrays.stream(QuickDecisionController.class.getDeclaredMethods())
                        .filter(m -> m.getName().equals("act")).findFirst().orElseThrow(),
                RequireWorkspaceAccess.class);
        assertNotNull(act);
        assertEquals("回答或批准执行请求", act.action());
        assertEquals("access.action.answer_or_approve_an_execution_request", act.actionKey());
        assertEquals(WorkspaceAccessLevel.READ_WRITE, act.value());
    }

    @Test
    void prepareAndActUseValidatedHumanIdentityAndWorkspace() {
        Object prepared = controller.prepare(40520L, true, true, "Bearer good-token");
        assertNotNull(prepared);

        var command = new QuickDecisionService.Command(7L, 2, "option", 0, null, null, 10064L);
        Object acted = controller.act(40520L, "Bearer good-token", command);
        assertNotNull(acted);

        verify(service).card(10015L, 40520L, 9001L, true, true);
        verify(service).act(10015L, 40520L, 9001L, command);
    }

    @Test
    void rejectsMissingOrMismatchedBearerIdentity() {
        BizException missing = assertThrows(BizException.class,
                () -> controller.prepare(40520L, false, false, "Token abc"));
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), missing.getCode());

        when(jwt.parse("blank-jti")).thenReturn(new TokenPayload(9001L, 10015L, " "));
        BizException blank = assertThrows(BizException.class,
                () -> controller.prepare(40520L, false, false, "Bearer blank-jti"));
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), blank.getCode());

        when(jwt.parse("other-user")).thenReturn(new TokenPayload(9002L, 10015L, "jti-2"));
        BizException mismatch = assertThrows(BizException.class,
                () -> controller.act(40520L, "Bearer other-user",
                        new QuickDecisionService.Command(7L, 2, "option", 0, null, null, null)));
        assertEquals(ErrorCode.UNAUTHORIZED.getCode(), mismatch.getCode());

        verify(service, never()).card(anyLong(), anyLong(), anyLong(), any(), anyBoolean());
        verify(service, never()).act(anyLong(), anyLong(), anyLong(), any());
    }
}
