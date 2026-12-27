package com.aliyun.autowonder.notification;

import com.aliyun.autowonder.approval.DiscussionService.MembersMentioned;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** A mention points to the original message. Never copy private discussion text into reminders. */
@Component
public class InAppDiscussionMentionedListener {
    private final NotifyService notifications;
    private final UserDao users;

    public InAppDiscussionMentionedListener(NotifyService notifications, UserDao users) {
        this.notifications = notifications;
        this.users = users;
    }

    @TransactionalEventListener
    public void onMentioned(MembersMentioned event) {
        UserDO sender = users.findById(event.senderId());
        String actor = sender == null ? "#" + event.senderId()
                : sender.getNickname() == null || sender.getNickname().isBlank() ? sender.getUsername() : sender.getNickname();
        NotifyEvent notification = new NotifyEvent();
        notification.setTenantId(event.tenantId());
        notification.setType("DISCUSSION_MENTION");
        notification.setTitleKey("notification.discussion.mention.title");
        notification.setContentKey("notification.discussion.mention.content");
        notification.setContentArgs(new Object[]{actor, event.workitemId(), event.workitemTitle()});
        notification.setRecipientIds(event.recipients());
        notification.setRefType("DISCUSSION_MESSAGE");
        notification.setRefId(event.messageId());
        notification.setLink("/discussions/" + event.discussionKey() + "?workspaceId=" + event.tenantId()
                + "&message=" + event.messageId());
        notifications.notify(notification);
    }
}
