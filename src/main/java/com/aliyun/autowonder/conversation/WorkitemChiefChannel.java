package com.aliyun.autowonder.conversation;

/**
 * Server-triggered workitem Chief channels. They may only read the current workitem and produce
 * text, so they must never inherit the private assistant's tools, repos or creator identity.
 */
public final class WorkitemChiefChannel {

    public static final String DISCUSSION = "WORKITEM_DISCUSSION";
    public static final String APPROVAL_CLASSIFICATION = "WORKITEM_APPROVAL_CLASSIFICATION";

    public static boolean isRestricted(String channel) {
        return DISCUSSION.equals(channel) || APPROVAL_CLASSIFICATION.equals(channel);
    }

    private WorkitemChiefChannel() {
    }
}
