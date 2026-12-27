package com.aliyun.autowonder.integration.feishu;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeishuBindingDaoTest {

    @Test
    void sharedBindingCountHandlesMissingConfigsAndEmptyResults() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        FeishuBindingDao dao = new FeishuBindingDao(jdbc);

        assertEquals(0L, dao.countSharedByConfig(null));

        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(3L);
        assertEquals(3L, dao.countSharedByConfig(5L));

        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(null);
        assertEquals(0L, dao.countSharedByConfig(5L));
    }

    @Test
    void markingSharedBindingsRequiresRebindTargetsThePlatformConfiguration() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        FeishuBindingDao dao = new FeishuBindingDao(jdbc);

        dao.markSharedNeedsRebind(20L, 9L);

        verify(jdbc).update(contains("needs_rebind=1"), eq(9L), eq(20L));
    }
}