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
package org.jivesoftware.smack.websocket.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URISyntaxException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.websocket.XmppWebSocketTransportModuleDescriptor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests how a connection behaves if the server closes the WebSocket. The modules which implement WebSockets extend this
 * class, so that the tests use the implementation found on the classpath.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public abstract class AbstractWebSocketConnectionTest {

    private static final int NORMAL_CLOSURE = 1000;
    private static final int GOING_AWAY = 1001;

    private static final String OPEN = "<open xmlns='urn:ietf:params:xml:ns:xmpp-framing' from='example.org' id='test' version='1.0'/>";
    private static final String FEATURES = "<stream:features xmlns:stream='http://etherx.jabber.org/streams'/>";
    private static final String CLOSE = "<close xmlns='urn:ietf:params:xml:ns:xmpp-framing'/>";

    /**
     * How long to wait for something that is expected to happen. This is less than the reply timeout.
     */
    private static final long TIMEOUT_SECONDS = 20;

    /**
     * Longer than the timeout of the tests, so that they fail if something waits for it.
     */
    private static final long REPLY_TIMEOUT = TimeUnit.MINUTES.toMillis(5);

    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final CompletableFuture<Exception> closedOnError = new CompletableFuture<>();

    private ServerSocket serverSocket;
    private ModularXmppClientToServerConnection connection;

    private interface Script {
        void run(Socket socket) throws IOException;
    }

    @BeforeEach
    public void createConnection() throws IOException, URISyntaxException {
        serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());

        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration
                        .builder();
        builder.removeAllModules();
        builder.addModule(XmppWebSocketTransportModuleDescriptor.getBuilder(builder)
                        .explicitlySetWebSocketEndpointAndDiscovery(
                                        "ws://" + serverSocket.getInetAddress().getHostAddress() + ":"
                                                        + serverSocket.getLocalPort() + "/ws", false)
                        .disableImplicitWebsocketEndpoint()
                        .build());
        builder.setXmppAddressAndPassword("user@example.org", "password");
        builder.setSecurityMode(SecurityMode.disabled);
        connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(REPLY_TIMEOUT);
        connection.addConnectionListener(new ConnectionListener() {
            @Override
            public void connectionClosed() {
                closed.complete(null);
            }

            @Override
            public void connectionClosedOnError(Exception e) {
                closedOnError.complete(e);
            }
        });
    }

    @AfterEach
    public void closeServerSocket() throws IOException {
        serverSocket.close();
    }

    /**
     * Accepts a WebSocket, runs the script, and waits until the client closed the TCP connection.
     */
    private FutureTask<Void> startServer(Script script) {
        FutureTask<Void> server = new FutureTask<>(() -> {
            try (Socket socket = serverSocket.accept()) {
                socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                script.run(socket);
                while (socket.getInputStream().read() >= 0) {
                    // Ignore what the client still sends.
                }
            }
            return null;
        });
        Thread thread = new Thread(server, "server");
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    private static void establishStream(Socket socket) throws IOException {
        WebSocketServerTestUtil.performOpeningHandshake(socket);
        WebSocketServerTestUtil.readUntil(socket, "<open");
        WebSocketServerTestUtil.sendText(socket, OPEN);
        WebSocketServerTestUtil.sendText(socket, FEATURES);
    }

    @Test
    public void serverClosesWebSocket() throws SmackException, IOException, XMPPException, InterruptedException,
                    ExecutionException, TimeoutException {
        CompletableFuture<Void> connected = new CompletableFuture<>();
        FutureTask<Void> server = startServer(socket -> {
            establishStream(socket);
            connected.join();
            WebSocketServerTestUtil.sendClose(socket, GOING_AWAY, "maintenance");
        });

        connection.connect();
        assertTrue(connection.isConnected());
        connected.complete(null);

        Exception exception = closedOnError.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals("WebSocketException: The server closed the WebSocket with status code 1001: maintenance",
                        exception.getMessage());
        assertFalse(connection.isConnected());
        server.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    public void serverClosesStreamAndWebSocket() throws SmackException, IOException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<Void> connected = new CompletableFuture<>();
        FutureTask<Void> server = startServer(socket -> {
            establishStream(socket);
            connected.join();
            WebSocketServerTestUtil.sendText(socket, CLOSE);
            WebSocketServerTestUtil.sendClose(socket, NORMAL_CLOSURE, "");
        });

        connection.connect();
        connected.complete(null);

        closed.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertFalse(connection.isConnected());
        server.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertFalse(closedOnError.isDone());
    }

    @Test
    public void serverClosesStreamAndWebSocketAfterDisconnect() throws SmackException, IOException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        testDisconnect(socket -> {
            WebSocketServerTestUtil.sendText(socket, CLOSE);
            WebSocketServerTestUtil.sendClose(socket, NORMAL_CLOSURE, "");
        });
    }

    @Test
    public void serverClosesOnlyWebSocketAfterDisconnect() throws SmackException, IOException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        testDisconnect(socket -> WebSocketServerTestUtil.sendClose(socket, NORMAL_CLOSURE, ""));
    }

    private void testDisconnect(Script answerToClose) throws SmackException, IOException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        FutureTask<Void> server = startServer(socket -> {
            establishStream(socket);
            WebSocketServerTestUtil.readUntil(socket, "<close");
            answerToClose.run(socket);
        });

        connection.connect();
        connection.disconnect();

        assertFalse(connection.isConnected());
        closed.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        server.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertFalse(closedOnError.isDone());
    }

    @Test
    public void serverClosesWebSocketInsteadOfOpeningStream() throws InterruptedException, ExecutionException,
                    TimeoutException {
        testConnectFails(socket -> {
            WebSocketServerTestUtil.performOpeningHandshake(socket);
            WebSocketServerTestUtil.readUntil(socket, "<open");
            WebSocketServerTestUtil.sendClose(socket, GOING_AWAY, "");
        });
    }

    /**
     * It depends on the timing if the WebSocket is closed before or after the connection uses it. The attempt to
     * connect has to fail right away in both cases.
     *
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the server failed.
     * @throws TimeoutException if the server did not finish in time.
     */
    @RepeatedTest(20)
    public void serverClosesWebSocketAfterOpeningHandshake() throws InterruptedException, ExecutionException,
                    TimeoutException {
        testConnectFails(socket -> {
            WebSocketServerTestUtil.performOpeningHandshake(socket);
            WebSocketServerTestUtil.sendClose(socket, GOING_AWAY, "");
        });
    }

    private void testConnectFails(Script script) throws InterruptedException, ExecutionException, TimeoutException {
        FutureTask<Void> server = startServer(script);

        assertThrows(SmackException.class, connection::connect);

        assertFalse(connection.isConnected());
        server.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
}
