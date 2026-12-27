package com.aliyun.autowonder.notification;

import com.aliyun.autowonder.user.UserSettingService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotifyServiceTitleArgsConstructorTest {

    private final NotificationDao notificationDao = mock(NotificationDao.class);
    private final NotifyPrefDao prefDao = mock(NotifyPrefDao.class);
    private final UserSettingService userSettings = mock(UserSettingService.class);


    @Test
    void fallsBackToTheStaticTitleArgumentsWhenNoResolverIsProvided() {
        when(userSettings.recipientLocale(9L)).thenReturn(Locale.US);
        NotifyService service = new NotifyService(notificationDao, prefDao, List.of(), userSettings);
        NotifyEvent event = new NotifyEvent();
        event.setTenantId(7L);
        event.setType("WORKITEM_EXECUTION_ABNORMAL");
        event.setTitleKey("notification.workitem_execution_abnormal.title");
        event.setTitle("默认标题");
        event.setTitleArgs(new Object[]{"Static work item", "42"});
        event.setRecipientIds(List.of(9L));

        service.notify(event);

        ArgumentCaptor<NotificationDO> captor = ArgumentCaptor.forClass(NotificationDO.class);
        verify(notificationDao).insert(captor.capture());
        assertEquals("Work item execution issue · Static work item (#42)", captor.getValue().getTitle());
    }

    @Test
    void rendersPerRecipientTitleArgumentsForLocalizedFallbacks() {
        when(userSettings.recipientLocale(9L)).thenReturn(Locale.US);
        NotifyService service = new NotifyService(notificationDao, prefDao, List.of(), userSettings);
        NotifyEvent event = new NotifyEvent();
        event.setTenantId(7L);
        event.setType("WORKITEM_EXECUTION_ABNORMAL");
        event.setTitleKey("notification.workitem_execution_abnormal.title");
        event.setTitle("默认标题");
        event.setTitleArgs(new Object[]{"默认工单", "42"});
        event.setTitleArgsResolver(locale -> new Object[]{"English work item", "42"});
        event.setRecipientIds(List.of(9L));

        service.notify(event);

        ArgumentCaptor<NotificationDO> captor = ArgumentCaptor.forClass(NotificationDO.class);
        verify(notificationDao).insert(captor.capture());
        assertEquals("Work item execution issue · English work item (#42)", captor.getValue().getTitle());
    }
}