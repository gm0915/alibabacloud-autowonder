package com.aliyun.autowonder.auth.directory;

final class DirectoryUpstreamException extends RuntimeException {
    private final String category;
    private final long retryAfterSeconds;

    DirectoryUpstreamException(String category) {
        this(category, 0);
    }

    DirectoryUpstreamException(String category, long retryAfterSeconds) {
        super(category);
        this.category = category;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    String category() {
        return category;
    }
}
