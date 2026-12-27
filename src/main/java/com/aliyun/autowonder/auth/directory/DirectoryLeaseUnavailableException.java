package com.aliyun.autowonder.auth.directory;

final class DirectoryLeaseUnavailableException extends RuntimeException {
    DirectoryLeaseUnavailableException() {
        super("DIRECTORY_LEASE_UNAVAILABLE");
    }
}
