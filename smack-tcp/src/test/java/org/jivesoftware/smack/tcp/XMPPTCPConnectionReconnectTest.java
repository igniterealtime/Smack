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
package org.jivesoftware.smack.tcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.ReconnectionManager;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.AlreadyConnectedException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.sm.StreamManagementException;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests of a {@link XMPPTCPConnection} that got disconnected, where the attempt to connect it again fails, using a
 * scripted server on the loopback interface.
 */
@Timeout(120)
public class XMPPTCPConnectionReconnectTest extends SmackTestSuite {

    private static final String SM_ID = "resumable";

    /**
     * If an attempt to reconnect fails, then the connection is disconnected, no matter if there is a stream which can be
     * resumed. This stream can still be resumed by the next attempt.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsDisconnectedAfterFailedReconnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                loginAndLoseConnection(connection, serverSocket);

                // The connection breaks while the client connects.
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.expectStreamOpen();
                    s.close();
                });
                assertThrows(SmackException.class, () -> connection.connect());
                server.get(30, TimeUnit.SECONDS);
                assertDisconnectedButResumable(connection);

                // The connection breaks while the client logs in.
                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.openStream(ScriptedServerConnection.MECHANISMS);
                    s.expectAuth();
                    s.close();
                });
                connection.connect();
                // The login only fails after the reply timeout.
                connection.setReplyTimeout(1000);
                assertThrows(SmackException.class, () -> connection.login());
                connection.setReplyTimeout(30_000);
                server.get(30, TimeUnit.SECONDS);
                // The connection is shut down by its reader thread, once the login failed.
                awaitDisconnected(connection);
                assertDisconnectedButResumable(connection);

                server = ScriptedServerConnection.accept(serverSocket, s -> s.loginAndResume(SM_ID));
                connection.connect();
                connection.login();
                assertTrue(connection.streamWasResumed());
                assertTrue(connection.isConnected());
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The reconnection manager must continue after a failed attempt to reconnect.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void reconnectionManagerContinuesAfterFailedReconnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            ReconnectionManager reconnectionManager = ReconnectionManager.getInstanceFor(connection);
            reconnectionManager.setFixedDelay(0);
            reconnectionManager.enableAutomaticReconnection();
            CompletableFuture<Void> streamResumed = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void authenticated(XMPPConnection connection, boolean resumed) {
                    if (resumed) {
                        streamResumed.complete(null);
                    }
                }
            });
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
                connection.connect();
                connection.login();
                ScriptedServerConnection firstConnection = server.get(30, TimeUnit.SECONDS);

                FutureTask<ScriptedServerConnection> reconnectServer = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.expectStreamOpen();
                    s.close();
                });
                firstConnection.close();
                reconnectServer.get(30, TimeUnit.SECONDS);

                server = ScriptedServerConnection.accept(serverSocket, s -> s.loginAndResume(SM_ID));
                streamResumed.get(30, TimeUnit.SECONDS);
                reconnectionManager.disableAutomaticReconnection();
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                reconnectionManager.disableAutomaticReconnection();
                reconnectionManager.abortPossiblyRunningReconnection();
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the application disconnects the connection while an attempt to log in fails, then the reconnection manager must
     * not connect it again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void reconnectionManagerDoesNotReconnectAfterDisconnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            ReconnectionManager reconnectionManager = ReconnectionManager.getInstanceFor(connection);
            reconnectionManager.setFixedDelay(1);
            try {
                loginAndLoseConnection(connection, serverSocket);

                // The connection breaks while the client logs in. The login only fails after the reply timeout. Until then,
                // it blocks the reader thread, which wants to report the error, and disconnect().
                connection.addConnectionListener(new ConnectionListener() {
                    @Override
                    public void connected(XMPPConnection connection) {
                        connection.setReplyTimeout(1000);
                    }
                });
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.openStream(ScriptedServerConnection.MECHANISMS);
                    s.expectAuth();
                    s.close();
                });
                reconnectionManager.enableAutomaticReconnection();
                FutureTask<Void> login = new FutureTask<>(() -> {
                    connection.connect();
                    connection.login();
                    return null;
                });
                new Thread(login, "Login").start();
                server.get(30, TimeUnit.SECONDS);
                connection.disconnect();
                assertThrows(ExecutionException.class, () -> login.get(30, TimeUnit.SECONDS));
                assertFalse(connection.isConnected());

                serverSocket.setSoTimeout(2500);
                assertThrows(SocketTimeoutException.class, () -> serverSocket.accept());
            } finally {
                reconnectionManager.disableAutomaticReconnection();
                reconnectionManager.abortPossiblyRunningReconnection();
                connection.instantShutdown();
            }
        }
    }

    /**
     * The unacknowledged stanzas belong to the stream that was lost. Hence they must not be dropped if the connection of
     * a failed attempt to reconnect gets closed.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unacknowledgedStanzasAreKeptIfFailedReconnectIsDisconnected() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
                connection.connect();
                connection.login();
                Message message = connection.getStanzaFactory().buildMessageStanza()
                                .to("bob@example.org")
                                .setBody("Not acknowledged")
                                .build();
                connection.sendStanza(message);
                server.get(30, TimeUnit.SECONDS).close();
                awaitDisconnected(connection);

                server = ScriptedServerConnection.accept(serverSocket, s -> s.rejectAuthentication());
                connection.connect();
                assertThrows(SASLErrorException.class, () -> connection.login());
                connection.disconnect();
                server.get(30, TimeUnit.SECONDS).close();
                assertFalse(connection.isConnected());
                assertFalse(connection.isAuthenticated());

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.login("another");
                    s.expect(message.getStanzaId());
                });
                connection.connect();
                connection.login();
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A server may terminate every new stream, for example because it is about to shut down. This does not affect the stream
     * that was lost before.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorOnNewStreamDoesNotAffectPreviousStream() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                Message message = loginAndLoseConnectionWithUnacknowledgedStanza(connection, serverSocket);

                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.expectStreamOpen();
                    s.sendStreamOpenWithoutFeatures();
                    s.send(ScriptedServerConnection.STREAM_ERROR);
                });
                SmackException exception = assertThrows(SmackException.class, () -> connection.connect());
                assertInstanceOf(StreamErrorException.class, exception.getCause());
                server.get(30, TimeUnit.SECONDS).close();
                assertDisconnectedButResumable(connection);

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.loginAndResume(SM_ID);
                    s.expect(message.getStanzaId());
                });
                connection.connect();
                connection.login();
                assertTrue(connection.streamWasResumed());

                // This connection is lost without a stream error, hence the stream can be resumed again.
                server.get(30, TimeUnit.SECONDS).close();
                awaitDisconnected(connection);
                assertDisconnectedButResumable(connection);

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.loginAndResume(SM_ID);
                    s.expect(message.getStanzaId());
                });
                connection.connect();
                connection.login();
                assertTrue(connection.streamWasResumed());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server terminates the stream after the client requested to resume the previous one, then this is not requested
     * again. But the unacknowledged stanzas are sent via the next stream.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void resumptionIsNotRequestedAgainAfterStreamError() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                Message message = loginAndLoseConnectionWithUnacknowledgedStanza(connection, serverSocket);

                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.loginAndExpectResume(SM_ID);
                    s.send(ScriptedServerConnection.STREAM_ERROR);
                });
                connection.connect();
                assertThrows(SmackException.class, () -> connection.login());
                server.get(30, TimeUnit.SECONDS).close();
                awaitDisconnected(connection);
                assertFalse(connection.isDisconnectedButSmResumptionPossible());

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.login("another");
                    s.expect(message.getStanzaId());
                });
                connection.connect();
                connection.login();
                assertFalse(connection.streamWasResumed());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server terminates a stream with stream management enabled, then the unacknowledged stanzas are not sent again,
     * as one of them may be the reason. See SMACK-696.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorEndsStreamManagementSession() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
                connection.connect();
                connection.login();
                Message message = sendMessage(connection);
                assertStreamErrorEndsSession(connection, serverSocket, server, message);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The same applies if the stanza was sent again because the stream was resumed. Otherwise the client could end up in a
     * loop.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorEndsResumedStreamManagementSession() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                Message message = loginAndLoseConnectionWithUnacknowledgedStanza(connection, serverSocket);

                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.loginAndResume(SM_ID));
                connection.connect();
                connection.login();
                assertTrue(connection.streamWasResumed());
                assertStreamErrorEndsSession(connection, serverSocket, server, message);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The same applies if the session was established after the server refused to resume the previous one.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorEndsStreamManagementSessionAfterRefusedResumption() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                loginAndLoseConnection(connection, serverSocket);

                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                                s -> s.loginAndRefuseResumption(SM_ID, "second"));
                connection.connect();
                connection.login();
                assertFalse(connection.streamWasResumed());
                Message message = sendMessage(connection);
                assertStreamErrorEndsSession(connection, serverSocket, server, message);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Let the server send a stream error once it received the message, and assert that the message is not sent again.
     */
    private static void assertStreamErrorEndsSession(XMPPTCPConnection connection, ServerSocket serverSocket,
                    FutureTask<ScriptedServerConnection> server, Message message) throws Exception {
        try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
            serverConnection.expect(message.getStanzaId());
            serverConnection.send(ScriptedServerConnection.STREAM_ERROR);
            awaitDisconnected(connection);
        }
        assertFalse(connection.isDisconnectedButSmResumptionPossible());

        FutureTask<ScriptedServerConnection> nextServer = ScriptedServerConnection.accept(serverSocket, s -> s.login("another"));
        connection.connect();
        // There is nothing left that could be resumed, hence the connection is just an ordinary connected one.
        assertThrows(AlreadyConnectedException.class, () -> connection.connect());
        connection.login();
        assertFalse(connection.streamWasResumed());
        try (ScriptedServerConnection serverConnection = nextServer.get(30, TimeUnit.SECONDS)) {
            assertEquals("", serverConnection.readAvailable());
        }
    }

    /**
     * If the server resumed another stream than the requested one, then the client must not request it again and again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void resumptionIsNotRequestedAgainAfterWrongStreamWasResumed() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            try {
                loginAndLoseConnection(connection, serverSocket);

                // The listeners are invoked in the order they were added, hence the one of the connection comes first.
                CompletableFuture<Void> closed = new CompletableFuture<>();
                connection.addConnectionListener(new ConnectionListener() {
                    @Override
                    public void connectionClosedOnError(Exception e) {
                        if (e instanceof StreamManagementException) {
                            closed.complete(null);
                        }
                    }
                });
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.loginAndExpectResume(SM_ID);
                    s.send("<resumed xmlns='urn:xmpp:sm:3' h='0' previd='wrong'/>");
                });
                connection.connect();
                assertThrows(SmackException.class, () -> connection.login());
                closed.get(30, TimeUnit.SECONDS);
                server.get(30, TimeUnit.SECONDS).close();

                server = ScriptedServerConnection.accept(serverSocket, s -> s.login("another"));
                connection.connect();
                connection.login();
                assertFalse(connection.streamWasResumed());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static Message sendMessage(XMPPTCPConnection connection) throws Exception {
        Message message = connection.getStanzaFactory().buildMessageStanza()
                        .to("bob@example.org")
                        .setBody("Not acknowledged")
                        .build();
        connection.sendStanza(message);
        return message;
    }

    private static Message loginAndLoseConnectionWithUnacknowledgedStanza(XMPPTCPConnection connection,
                    ServerSocket serverSocket) throws Exception {
        FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
        connection.connect();
        connection.login();
        Message message = sendMessage(connection);
        try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
            serverConnection.expect(message.getStanzaId());
        }
        awaitDisconnected(connection);
        assertDisconnectedButResumable(connection);
        return message;
    }

    /**
     * The time for which a stream can be resumed starts once the connection is lost. A failed attempt to connect again does
     * not start it anew, as the application could otherwise go on to send stanzas on a stream which no longer exists.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws IOException if an I/O error occurs.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the test is interrupted.
     * @throws ExecutionException if the server failed.
     * @throws TimeoutException if the server did not finish in time.
     */
    @Test
    public void failedConnectDoesNotExtendResumptionPeriod() throws SmackException, IOException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        XMPPTCPConnection connection = createConnection(serverSocket);
        try (serverSocket) {
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
            connection.connect();
            connection.login();
            server.get(30, TimeUnit.SECONDS).close();
            awaitDisconnected(connection);
        }
        final Long shutdownTimestamp = connection.packetWriter.shutdownTimestamp;
        Thread.sleep(10);

        assertThrows(SmackException.class, () -> connection.connect());
        assertDisconnectedButResumable(connection);
        assertEquals(shutdownTimestamp, connection.packetWriter.shutdownTimestamp);

        // There is nothing to disconnect, so this does not affect the stream either.
        connection.disconnect();
        assertDisconnectedButResumable(connection);
        assertEquals(shutdownTimestamp, connection.packetWriter.shutdownTimestamp);
    }

    /**
     * If the connection was lost, then a custom unavailable presence can not be sent. Nevertheless, the listeners must be told
     * that the connection was closed on request, as otherwise it would be reconnected.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void listenersAreNotifiedIfResumableConnectionIsDisconnectedWithPresence() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createConnection(serverSocket);
            loginAndLoseConnection(connection, serverSocket);
            AtomicInteger closed = new AtomicInteger();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    closed.incrementAndGet();
                }
            });

            Presence presence = connection.getStanzaFactory().buildPresenceStanza()
                            .ofType(Presence.Type.unavailable)
                            .setStatus("On vacation")
                            .build();
            connection.disconnect(presence);
            assertEquals(1, closed.get());
        }
    }

    private static void loginAndLoseConnection(XMPPTCPConnection connection, ServerSocket serverSocket)
                    throws Exception {
        FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> s.login(SM_ID));
        connection.connect();
        connection.login();
        server.get(30, TimeUnit.SECONDS).close();
        awaitDisconnected(connection);
        assertDisconnectedButResumable(connection);
    }

    private static void assertDisconnectedButResumable(XMPPTCPConnection connection) {
        assertFalse(connection.isConnected());
        assertFalse(connection.isAuthenticated());
        assertTrue(connection.isDisconnectedButSmResumptionPossible());
    }

    static void awaitDisconnected(XMPPTCPConnection connection) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            // The connection is shut down while its monitor is held.
            synchronized (connection) {
                if (!connection.isConnected()) {
                    return;
                }
            }
            assertTrue(System.currentTimeMillis() < deadline, "The connection is still connected");
            Thread.sleep(10);
        }
    }

    private static XMPPTCPConnection createConnection(ServerSocket serverSocket) throws IOException {
        XMPPTCPConnectionConfiguration configuration = XMPPTCPConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false)
                        .build();
        XMPPTCPConnection connection = new XMPPTCPConnection(configuration);
        // The machine may be loaded, do not let connect() and login() fail because the scripted server was slow.
        connection.setReplyTimeout(30_000);
        return connection;
    }
}
