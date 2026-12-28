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
import static org.mockito.Mockito.withSettings;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URISyntaxException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.websocket.XmppWebSocketTransportModuleDescriptor;
import org.jivesoftware.smack.websocket.impl.WebSocketConnectionHandle;
import org.jivesoftware.smack.websocket.rce.WebSocketRemoteConnectionEndpoint;
import org.jivesoftware.smack.websocket.test.WebSocketServerTestUtil;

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

    // Establishes a WebSocket to a server which does not read anything after the opening handshake.
    @BeforeEach
    public void connect() throws IOException, URISyntaxException, InterruptedException, ExecutionException {
        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        // Must be small, so that the client can not send much without the server reading it.
        serverSocket.setReceiveBufferSize(4096);

        webSocket = createWebSocket();

        serverSideSocket = serverSocket.accept();
        WebSocketServerTestUtil.performOpeningHandshake(serverSideSocket);
        webSocket.getFuture().get();
    }

    @AfterEach
    public void closeSockets() throws IOException {
        if (serverSideSocket != null) {
            serverSideSocket.close();
        }
        serverSocket.close();
    }

    // Creates a WebSocket, whose opening handshake the server does not answer yet.
    private Java11WebSocket createWebSocket() throws URISyntaxException {
        return createWebSocket(connectionInternal);
    }

    private Java11WebSocket createWebSocket(ModularXmppClientToServerConnectionInternal connectionInternal)
                    throws URISyntaxException {
        WebSocketRemoteConnectionEndpoint endpoint = WebSocketRemoteConnectionEndpoint.from(
                        "ws://" + serverSocket.getInetAddress().getHostAddress() + ":" + serverSocket.getLocalPort() + "/ws");
        return new Java11WebSocket(endpoint, new WebSocketConnectionHandle(connectionInternal));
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

    /**
     * A WebSocket gets disconnected before it is connected if the server did not answer in time. If it answers later,
     * then the WebSocket has to be closed, and nothing must be reported, as the connection may use another WebSocket.
     *
     * @throws IOException if an I/O error occurs.
     * @throws URISyntaxException if the URI of the endpoint is invalid.
     */
    @Test
    public void webSocketIsClosedIfConnectedAfterDisconnect() throws IOException, URISyntaxException {
        Java11WebSocket lateWebSocket = createWebSocket();
        try (Socket lateServerSideSocket = serverSocket.accept()) {
            lateServerSideSocket.setSoTimeout((int) JOIN_TIMEOUT);

            lateWebSocket.disconnect(NORMAL_CLOSURE, "bye");
            WebSocketServerTestUtil.performOpeningHandshake(lateServerSideSocket);

            assertEquals(-1, lateServerSideSocket.getInputStream().read());
        }
        assertFalse(lateWebSocket.getFuture().isDone());
        verify(connectionInternal, never()).notifyConnectionError(any());
    }

    /**
     * The TCP connection to a server which never answers the opening handshake must not stay open forever.
     *
     * @throws IOException if an I/O error occurs.
     * @throws URISyntaxException if the URI of the endpoint is invalid.
     */
    @Test
    public void tcpConnectionIsClosedIfServerNeverAnswers() throws IOException, URISyntaxException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                        .builder();
        builder.removeAllModules();
        builder.addModule(XmppWebSocketTransportModuleDescriptor.class);
        builder.setXmppAddressAndPassword("user@example.org", "password");
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(100);
        ModularXmppClientToServerConnectionInternal connectionInternal = mock(
                        ModularXmppClientToServerConnectionInternal.class,
                        withSettings().useConstructor(connection, null, null));

        Java11WebSocket unansweredWebSocket = createWebSocket(connectionInternal);
        try (Socket silentServerSideSocket = serverSocket.accept()) {
            silentServerSideSocket.setSoTimeout((int) JOIN_TIMEOUT);

            unansweredWebSocket.disconnect(NORMAL_CLOSURE, "bye");

            // Read the request, until the client closes the connection.
            silentServerSideSocket.getInputStream().readAllBytes();
        }
        verify(connectionInternal, never()).notifyConnectionError(any());
    }
}
