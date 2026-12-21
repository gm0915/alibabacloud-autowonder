package com.aliyun.autowonder.im;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.integration.dingtalk.DingtalkRobotBindingDao;
import com.aliyun.autowonder.integration.feishu.FeishuBindingDao;
import com.aliyun.autowonder.integration.wecom.WecomBinding;
import com.aliyun.autowonder.integration.wecom.WecomBindingDao;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WecomIdentityGuardTest {

    @Test
    void rejectsAGroupBoundToAnotherWorkspaceButAllowsEditingTheSameRow() {
        PlatformImChannelConfigDao configDao = mock(PlatformImChannelConfigDao.class);
        WecomBindingDao wecom = mock(WecomBindingDao.class);
        WecomBinding existing = new WecomBinding();
        existing.setId(5L);
        existing.setTenantId(2L);
        when(wecom.findSharedByConfigAndGroup(9L, "wr-1")).thenReturn(existing);
        ImChannelIdentityGuard guard = new ImChannelIdentityGuard(configDao,
                mock(DingtalkRobotBindingDao.class), mock(FeishuBindingDao.class), wecom);

        BizException error = assertThrows(BizException.class,
                () -> guard.assertGroupAvailable("WECOM", 9L, "wr-1", null));
        assertEquals("10409", error.getCode());

        assertDoesNotThrow(() -> guard.assertGroupAvailable("WECOM", 9L, "wr-1", 5L));
        assertDoesNotThrow(() -> guard.assertGroupAvailable("WECOM", null, "wr-1", null));
        assertDoesNotThrow(() -> guard.assertGroupAvailable("WECOM", 9L, " ", null));
    }

    @Test
    void wecomHasNoLegacyBindingIdentityToConflictWith() {
        ImChannelIdentityGuard guard = new ImChannelIdentityGuard(
                mock(PlatformImChannelConfigDao.class), mock(DingtalkRobotBindingDao.class),
                mock(FeishuBindingDao.class), mock(WecomBindingDao.class));

        assertDoesNotThrow(() -> guard.assertGroupChatIdentityAvailable("WECOM", "bot-1", null));
        assertDoesNotThrow(() -> guard.assertLegacyIdentityAvailable("WECOM", "bot-1", null));
    }
}