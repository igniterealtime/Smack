/*
 *
 * Copyright 2026 Florian Schmaus.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jivesoftware.smack.websocket.okhttp;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.impl.WebSocketConnectionHandle;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

import org.junit.jupiter.api.Test;

public class OkHttpWebSocketTest {

    private static final String CLOSE_ELEMENT = "<close xmlns='urn:ietf:params:xml:ns:xmpp-framing'/>";

    private static final String MESSAGE = "<message xmlns='jabber:client' to='alice@example.org'/>";

    /**
     * OkHttp keeps invoking the listener of a WebSocket after it got disconnected, until the server answered the close
     * frame, or until the close timeout expired. By then the connection may use a new WebSocket, hence what OkHttp
     * reports for the disconnected WebSocket must be ignored.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void nothingIsReportedAfterWebSocketGotDisconnected() throws Exception {
        // A server which never answers the opening handshake of the WebSocket, so that the connection attempt which
        // OkHttp starts does not interfere with this test.
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // The constructor encloses an IPv6 address in brackets, which the loopback address may be.
            URI uri = new URI("ws", null, serverSocket.getInetAddress().getHostAddress(), serverSocket.getLocalPort(),
                            "/ws", null, null);
            WebSocketRemoteConnectionEndpoint endpoint = WebSocketRemoteConnectionEndpoint.from(uri);
            ModularXmppClientToServerConnectionInternal connectionInternal = mock(
                            ModularXmppClientToServerConnectionInternal.class);
            OkHttpWebSocket webSocket = new OkHttpWebSocket(endpoint, new WebSocketConnectionHandle(connectionInternal));

            webSocket.listener.onOpen(null, null);

            // What OkHttp reports before the WebSocket got disconnected reaches the connection.
            webSocket.listener.onMessage(null, CLOSE_ELEMENT);
            webSocket.listener.onMessage(null, MESSAGE);
            webSocket.listener.onFailure(null, new IOException("Test failure before disconnect"), null);
            verify(connectionInternal, times(1)).onStreamClosed();
            verify(connectionInternal, times(1)).parseAndProcessElement(anyString());
            verify(connectionInternal, times(1)).notifyConnectionError(any());

            webSocket.disconnect(1000, "Test");

            // What OkHttp reports afterwards does not.
            webSocket.listener.onMessage(null, CLOSE_ELEMENT);
            webSocket.listener.onMessage(null, MESSAGE);
            webSocket.listener.onFailure(null, new IOException("Test failure after disconnect"), null);
            verify(connectionInternal, times(1)).onStreamClosed();
            verify(connectionInternal, times(1)).parseAndProcessElement(anyString());
            verify(connectionInternal, times(1)).notifyConnectionError(any());
        }
    }

}
