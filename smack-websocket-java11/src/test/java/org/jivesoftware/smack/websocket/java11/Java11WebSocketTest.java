/*
 *
 * Copyright 2026 Florian Schmaus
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
package org.jivesoftware.smack.websocket.java11;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.impl.WebSocketConnectionHandle;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class Java11WebSocketTest {

    private static final int NORMAL_CLOSURE = 1000;
    private static final int CLOSE_FRAME_FIRST_BYTE = 0x88;
    private static final long JOIN_TIMEOUT = TimeUnit.SECONDS.toMillis(20);

    private final ModularXmppClientToServerConnectionInternal connectionInternal = mock(
                    ModularXmppClientToServerConnectionInternal.class);

    private ServerSocket serverSocket;
    private Socket serverSideSocket;
    private Java11WebSocket webSocket;

    /**
     * Establishes a WebSocket to a server which does not read anything after the opening handshake.
     */
    @BeforeEach
    public void connect() throws Exception {
        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        // Must be small, so that the client can not send much without the server reading it.
        serverSocket.setReceiveBufferSize(4096);

        WebSocketRemoteConnectionEndpoint endpoint = WebSocketRemoteConnectionEndpoint.from(
                        "ws://" + serverSocket.getInetAddress().getHostAddress() + ":" + serverSocket.getLocalPort() + "/ws");
        webSocket = new Java11WebSocket(endpoint, new WebSocketConnectionHandle(connectionInternal));

        serverSideSocket = serverSocket.accept();
        performOpeningHandshake(serverSideSocket);
        webSocket.getFuture().getOrThrow();
    }

    @AfterEach
    public void closeSockets() throws IOException {
        if (serverSideSocket != null) {
            serverSideSocket.close();
        }
        serverSocket.close();
    }

    private static void performOpeningHandshake(Socket socket) throws Exception {
        StringBuilder request = new StringBuilder();
        InputStream inputStream = socket.getInputStream();
        while (request.indexOf("\r\n\r\n") < 0) {
            request.append((char) inputStream.read());
        }

        String key = null;
        for (String line : request.toString().split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(':') + 1).trim();
            }
        }

        byte[] digest = MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(digest) + "\r\n"
                        + "Sec-WebSocket-Protocol: xmpp\r\n\r\n";
        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Starts a thread which is blocked in send(), as the server does not read what is sent.
     */
    private Thread startBlockedSend() throws InterruptedException {
        String element = "a".repeat(32 * 1024 * 1024);
        Thread thread = new Thread(() -> webSocket.send(element), "blocked send");
        thread.setDaemon(true);
        thread.start();

        thread.join(500);
        assertTrue(thread.isAlive());
        return thread;
    }

    @Test
    public void disconnectSendsCloseFrame() throws Exception {
        webSocket.disconnect(NORMAL_CLOSURE, "bye");

        assertEquals(CLOSE_FRAME_FIRST_BYTE, serverSideSocket.getInputStream().read());
    }

    @Test
    public void disconnectDoesNotWaitForeverIfServerDoesNotRead() throws Exception {
        Thread sendThread = startBlockedSend();

        Thread disconnectThread = new Thread(() -> webSocket.disconnect(NORMAL_CLOSURE, "bye"), "disconnect");
        disconnectThread.setDaemon(true);
        disconnectThread.start();

        disconnectThread.join(JOIN_TIMEOUT);
        assertFalse(disconnectThread.isAlive(), "disconnect() still waits");

        // Disconnecting also causes the blocked send() to return. But this must not be reported as connection error, as
        // the connection may already use a new WebSocket.
        sendThread.join(JOIN_TIMEOUT);
        assertFalse(sendThread.isAlive(), "send() still waits");
        verify(connectionInternal, never()).notifyConnectionError(any());
    }

    @Test
    public void disconnectCanBeInterrupted() throws Exception {
        Thread sendThread = startBlockedSend();

        Thread.currentThread().interrupt();
        webSocket.disconnect(NORMAL_CLOSURE, "bye");
        assertTrue(Thread.interrupted(), "The interrupt status was not restored");

        sendThread.join(JOIN_TIMEOUT);
        assertFalse(sendThread.isAlive(), "send() still waits");
    }
}
