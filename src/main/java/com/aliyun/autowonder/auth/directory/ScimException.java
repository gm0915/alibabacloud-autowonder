package com.aliyun.autowonder.auth.directory;

public class ScimException extends RuntimeException {
    final int status;
    final String type;

    ScimException(int status, String type) {
        super("SCIM " + status + " " + type);
        this.status = status;
        this.type = type;
    }
}
