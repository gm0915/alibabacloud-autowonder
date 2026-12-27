package com.aliyun.autowonder.email;

import java.util.Map;

record MailContent(String subject, String text, String html, Map<String, byte[]> images) {
    @Override
    public String toString() {
        return "MailContent[redacted]";
    }
}
