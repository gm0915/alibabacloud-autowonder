package com.aliyun.autowonder.integration.wecom;

/** Minimal socket seam so the long-connection manager is testable without a network. */
public interface WecomSocketTransport {

    interface Listener {
        void onOpen();

        void onText(String frame);

        void onFailure(Throwable error);

        /**
         * Signals a server or transport initiated close. Implementations must invoke this at most
         * once per connection so a half-open socket is removed and rebuilt with backoff.
         */
        void onClose(int statusCode, String reason);
    }

    void connect(Listener listener) throws Exception;

    void send(String frame) throws Exception;

    void close();
}