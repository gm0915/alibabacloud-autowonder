package com.aliyun.autowonder.integration.wecom;

import java.net.URI;
import java.net.http.WebSocket;

/** Opens one WebSocket; a seam so the transport logic is testable without a network. */
@FunctionalInterface
interface WecomWebSocketOpener {
    WebSocket open(URI uri, WebSocket.Listener listener) throws Exception;
}