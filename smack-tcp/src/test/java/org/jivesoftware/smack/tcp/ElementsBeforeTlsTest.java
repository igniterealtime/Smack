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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.ConnectionConfiguration;
import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.SecurityRequiredByClientException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.sm.StreamManagementModule;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.TLSUtils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that only the elements which are necessary to negotiate TLS are sent and processed before TLS is established, if
 * the client requires TLS, using a scripted server on the loopback interface.
 */
@Timeout(120)
public class ElementsBeforeTlsTest extends SmackTestSuite {

    private static final Logger LOGGER = Logger.getLogger(ElementsBeforeTlsTest.class.getName());

    private static final String SM_ID = "resumable";

    private static final HostnameVerifier ACCEPT_ALL = (hostname, sslSession) -> true;

    private enum ConnectionType {
        xmppTcpConnection {
            @Override
            AbstractXMPPConnection create(ServerSocket serverSocket, HostnameVerifier hostnameVerifier) throws Exception {
                return createXmppTcpConnection(serverSocket, hostnameVerifier);
            }
        },
        modular {
            @Override
            AbstractXMPPConnection create(ServerSocket serverSocket, HostnameVerifier hostnameVerifier) throws Exception {
                return new ModularXmppClientToServerConnection(
                                configure(ModularXmppClientToServerConnectionConfiguration.builder(), serverSocket, hostnameVerifier)
                                .build());
            }
        },
        ;

        abstract AbstractXMPPConnection create(ServerSocket serverSocket, HostnameVerifier hostnameVerifier) throws Exception;
    }

    /**
     * The unacknowledged stanzas must neither be sent nor get lost, no matter what is received before TLS is
     * established. They are sent once the stream is resumed.
     *
     * @param elements the elements the server sends after it opened the stream.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "<enabled xmlns='urn:xmpp:sm:3' id='other' resume='true'/><resumed xmlns='urn:xmpp:sm:3' h='0' previd='other'/>",
        "<resumed xmlns='urn:xmpp:sm:3' h='0' previd='" + SM_ID + "'/>",
        "<a xmlns='urn:xmpp:sm:3' h='1'/>",
        "<r xmlns='urn:xmpp:sm:3'/>",
        "<failed xmlns='urn:xmpp:sm:3'/>",
        ScriptedServerConnection.STREAM_ERROR,
        "</stream:stream>",
    })
    public void unacknowledgedStanzasAreKept(String elements) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            try {
                loginAndLoseConnection(connection, serverSocket, sslContext);
                Message message = createMessage(connection);
                connection.sendStanza(message);

                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> s.send(elements));
                assertThrows(SmackException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));

                assertSentOnceAfterResumption(message, connection, serverSocket, sslContext);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the previous stream can not be resumed, then its unacknowledged stanzas are sent once a new stream is established,
     * no matter how a stream was terminated in between, before TLS was established.
     *
     * @param elements what the server sends after it opened the stream.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        ScriptedServerConnection.STREAM_ERROR,
        "</stream:stream>",
    })
    public void unacknowledgedStanzasAreKeptWithoutResumption(String elements) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.loginWithoutSmResumption();
                });
                connection.connect();
                connection.login();
                Message message = createMessage(connection);
                connection.sendStanza(message);
                try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
                    serverConnection.expect(message.getStanzaId());
                }
                XMPPTCPConnectionReconnectTest.awaitDisconnected(connection);
                assertFalse(connection.isDisconnectedButSmResumptionPossible());

                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> s.send(elements));
                assertThrows(SmackException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.loginWithoutSmResumption();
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
     * If the stream is closed before TLS is established, then this is a connection error. It must not look like an orderly
     * disconnect, as the reconnection manager would give up on the connection.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void closedStreamIsConnectionError(ConnectionType connectionType) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
            connection.setReplyTimeout(30_000);
            CompletableFuture<Exception> closed = getConnectionClosedFuture(connection);
            try {
                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> s.send("</stream:stream>"));
                SmackException exception = assertThrows(SmackException.class, () -> connection.connect());
                assertInstanceOf(SecurityRequiredByClientException.class, exception.getCause());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));
                assertFalse(connection.isConnected());
                assertInstanceOf(SecurityRequiredByClientException.class, closed.get(30, TimeUnit.SECONDS));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the stream is closed, without TLS, right after the server accepted the request for TLS, then this must not cause
     * the connection to be disconnected once it is secured.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void securedConnectionIsNotDisconnectedByEarlierClosedStream(ConnectionType connectionType) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
            connection.setReplyTimeout(30_000);
            CompletableFuture<Exception> closed = getConnectionClosedFuture(connection);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.openStream(ScriptedServerConnection.STARTTLS);
                    s.proceedWithTls(sslContext, "</stream:stream>");
                    s.openStream(ScriptedServerConnection.MECHANISMS);
                });
                switch (connectionType) {
                case xmppTcpConnection:
                    // Discards everything that was received before TLS.
                    connection.connect();
                    server.get(30, TimeUnit.SECONDS);
                    assertThrows(TimeoutException.class, () -> closed.get(500, TimeUnit.MILLISECONDS));
                    assertTrue(connection.isConnected());
                    server.get().close();
                    break;
                case modular:
                    // Already processed it when TLS is initiated.
                    SmackException exception = assertThrows(SmackException.class, () -> connection.connect());
                    assertInstanceOf(SecurityRequiredByClientException.class, exception.getCause());
                    assertInstanceOf(SecurityRequiredByClientException.class, closed.get(30, TimeUnit.SECONDS));
                    break;
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server closes the stream after TLS was established, then this is an orderly disconnect.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void closedStreamOfSecuredConnectionIsOrderlyDisconnect(ConnectionType connectionType) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
            connection.setReplyTimeout(30_000);
            CompletableFuture<Exception> closed = getConnectionClosedFuture(connection);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.openStream(ScriptedServerConnection.MECHANISMS);
                });
                connection.connect();
                try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
                    serverConnection.send("</stream:stream>");
                    assertNull(closed.get(30, TimeUnit.SECONDS));
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Get notified once the connection is closed.
     *
     * @param connection the connection.
     * @return a future which is completed with the connection error, or with <code>null</code> if the connection was
     *         disconnected orderly.
     */
    private static CompletableFuture<Exception> getConnectionClosedFuture(AbstractXMPPConnection connection) {
        final CompletableFuture<Exception> closed = new CompletableFuture<>();
        connection.addConnectionListener(new ConnectionListener() {
            @Override
            public void connectionClosed() {
                closed.complete(null);
            }
            @Override
            public void connectionClosedOnError(Exception e) {
                closed.complete(e);
            }
        });
        return closed;
    }

    /**
     * A stanza which is sent while the client reconnects, and there is a stream which can be resumed, is only sent once
     * this stream was resumed.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentWhileReconnectingIsWithheld() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            try {
                loginAndLoseConnection(connection, serverSocket, sslContext);

                Message message = createMessage(connection);
                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> connection.sendStanza(message));
                assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));

                assertSentOnceAfterResumption(message, connection, serverSocket, sslContext);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Like {@link #stanzaSentWhileReconnectingIsWithheld()} and {@link #unacknowledgedStanzasAreKept(String)}, but for the
     * stream management of the modular connection.
     *
     * @param elements the elements the server sends after it opened the stream.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "<enabled xmlns='urn:xmpp:sm:3' id='other' resume='true'/><resumed xmlns='urn:xmpp:sm:3' h='0' previd='other'/>",
        "<resumed xmlns='urn:xmpp:sm:3' h='0' previd='" + SM_ID + "'/>",
        "<a xmlns='urn:xmpp:sm:3' h='1'/>",
        "<r xmlns='urn:xmpp:sm:3'/>",
        "<failed xmlns='urn:xmpp:sm:3'/>",
        ScriptedServerConnection.STREAM_ERROR,
        "</stream:stream>",
    })
    public void stanzasOfModularConnectionAreWithheld(String elements) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnectionConfiguration.Builder builder = configure(
                            ModularXmppClientToServerConnectionConfiguration.builder(), serverSocket, ACCEPT_ALL);
            builder.with(StreamManagementModuleDescriptor.Builder.class).buildModule();
            ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
            connection.setReplyTimeout(30_000);
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            try {
                Message unacknowledged = createMessage(connection);
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.login(SM_ID);
                    s.expect(unacknowledged.getStanzaId());
                });
                connection.connect();
                connection.login();
                connection.sendStanza(unacknowledged);
                server.get(30, TimeUnit.SECONDS);
                connection.instantShutdown();
                server.get().close();
                assertTrue(smModule.isDisconnectedButSmResumptionPossible());

                Message first = createMessage(connection);
                Message second = createMessage(connection);
                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> {
                    connection.sendStanza(first);
                    connection.sendStanzaNonBlocking(second);
                    s.send(elements);
                });
                assertThrows(SmackException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.loginAndResume(SM_ID);
                    s.expect(unacknowledged.getStanzaId());
                    s.expect(first.getStanzaId());
                    s.expect(second.getStanzaId());
                });
                connection.connect();
                connection.login();
                assertTrue(smModule.streamWasResumed());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Without a stream which can be resumed, sending a stanza before TLS is established fails.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void stanzaCanNotBeSentWhileConnecting(ConnectionType connectionType) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
            connection.setReplyTimeout(30_000);
            try {
                assertThrows(NotConnectedException.class, () -> connection.sendStanza(createMessage(connection)));

                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> {
                    assertThrows(NotConnectedException.class, () -> connection.sendStanza(createMessage(connection)));
                    assertThrows(NotConnectedException.class,
                                    () -> connection.sendStanzaNonBlocking(createMessage(connection)));
                });
                assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The writer thread of a previous connection may still hold a stanza, because it was about to defer it. This stanza
     * must not be written to the next connection before TLS is established.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaHeldByPreviousWriterIsWithheld() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            final CompletableFuture<Void> deferring = new CompletableFuture<>();
            final CompletableFuture<Void> deferred = new CompletableFuture<>();
            try {
                FutureTask<ScriptedServerConnection> server = login(connection, serverSocket, sslContext);
                connection.setBundleandDeferCallback(bundleAndDefer -> {
                    deferring.complete(null);
                    deferred.join();
                    return 0;
                });
                Message message = createMessage(connection);
                connection.sendStanza(message);
                deferring.get(30, TimeUnit.SECONDS);
                // Do not wait long for the writer thread to terminate, as it does not.
                connection.setReplyTimeout(100);
                connection.instantShutdown();
                connection.setReplyTimeout(30_000);
                connection.setBundleandDeferCallback(null);
                server.get(30, TimeUnit.SECONDS).close();

                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> deferred.complete(null));
                assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));

                assertSentOnceAfterResumption(message, connection, serverSocket, sslContext);
            } finally {
                deferred.complete(null);
                connection.instantShutdown();
            }
        }
    }

    /**
     * A stanza which is deferred is sent when the connection is disconnected, instead of being left to the next one.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void deferredStanzaIsSentOnDisconnect() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            final CompletableFuture<Void> deferring = new CompletableFuture<>();
            try {
                ScriptedServerConnection server = login(connection, serverSocket, sslContext).get(30, TimeUnit.SECONDS);
                connection.setBundleandDeferCallback(bundleAndDefer -> {
                    deferring.complete(null);
                    return 60_000;
                });
                Message message = createMessage(connection);
                connection.sendStanza(message);
                deferring.get(30, TimeUnit.SECONDS);

                FutureTask<Void> disconnect = new FutureTask<>(() -> connection.disconnect(), null);
                connection.setReplyTimeout(10_000);
                new Thread(disconnect, "disconnect()").start();
                server.expect(message.getStanzaId());
                server.expect("</stream:stream>");
                server.send("</stream:stream>");
                disconnect.get(30, TimeUnit.SECONDS);
                server.close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A request to acknowledge stanzas is answered, even if the application tried to send an acknowledgement before TLS was
     * established.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void ackRequestIsAnsweredAfterAckWasWithheld() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = createXmppTcpConnection(serverSocket, ACCEPT_ALL);
            try {
                loginAndLoseConnection(connection, serverSocket, sslContext);

                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.expectStreamOpen();
                    connection.sendSmAcknowledgement();
                    assertEquals("", s.readAvailable());
                    s.sendStreamOpen(ScriptedServerConnection.STARTTLS);
                    s.proceedWithTls(sslContext, "");
                    s.loginAndResume(SM_ID);
                });
                connection.connect();
                connection.login();
                try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
                    serverConnection.send("<r xmlns='urn:xmpp:sm:3'/>");
                    String answer = serverConnection.readAvailable();
                    assertTrue(answer.startsWith("<a "), answer);
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Stanzas which were not written before the connection was lost must not be written to the next one.
     *
     * @param securityMode the security mode.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(value = SecurityMode.class, names = { "required", "ifpossible" })
    public void stanzasLeftInQueueAreNotSentByNextConnection(SecurityMode securityMode) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = new XMPPTCPConnection(
                            configure(XMPPTCPConnectionConfiguration.builder(), serverSocket, ACCEPT_ALL)
                            .setSecurityMode(securityMode)
                            .build());
            connection.setReplyTimeout(30_000);
            connection.setUseStreamManagement(false);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.loginWithoutSm();
                });
                connection.connect();
                connection.login();
                ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS);

                // The server does not read these, hence most of them do not get beyond the queue of the writer.
                String body = String.join("", Collections.nCopies(64 * 1024, "x"));
                for (int i = 0; i < 400; i++) {
                    connection.sendStanza(connection.getStanzaFactory().buildMessageStanza()
                                    .to("bob@example.org")
                                    .setBody(body)
                                    .build());
                }
                serverConnection.close();
                XMPPTCPConnectionReconnectTest.awaitDisconnected(connection);

                CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> { });
                if (securityMode == SecurityMode.required) {
                    assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
                } else {
                    connection.connect();
                    connection.instantShutdown();
                }
                assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Stanzas which are received before TLS is established must neither be passed to the listeners nor be answered.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void stanzasReceivedBeforeTlsAreNotProcessed(ConnectionType connectionType) throws Exception {
        final String[] elements = {
            "<message from='bob@example.org/x'><body>Hi</body></message>",
            "<message xmlns='urn:ietf:params:xml:ns:xmpp-tls' from='bob@example.org/x'><body>Hi</body></message>",
            "<stream:message from='bob@example.org/x'><body>Hi</body></stream:message>",
            "<presence from='bob@example.org/x'/>",
            "<iq type='get' id='request' from='bob@example.org/x'><query xmlns='urn:example:unknown'/></iq>",
        };
        for (String element : elements) {
            try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
                connection.setReplyTimeout(30_000);
                List<Stanza> processed = new CopyOnWriteArrayList<>();
                connection.addSyncStanzaListener(stanza -> processed.add(stanza), stanza -> true);
                try {
                    CompletableFuture<String> sent = acceptWithoutTls(serverSocket, s -> s.send(element));
                    SmackException exception = assertThrows(SmackException.class, () -> connection.connect(), element);
                    assertInstanceOf(SecurityRequiredByClientException.class, exception.getCause(), element);
                    assertOnlyStreamOpen(sent.get(30, TimeUnit.SECONDS));
                    assertTrue(processed.isEmpty(), element);
                    assertFalse(connection.isConnected());
                } finally {
                    connection.instantShutdown();
                }
            }
        }
    }

    /**
     * What was received before TLS must not become part of the stream which is received via TLS, not even if it is an
     * incomplete element which that stream would complete.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void plainTextIsDiscardedOnceTlsIsEstablished(ConnectionType connectionType) throws Exception {
        // The quotes of the last attribute are closed by the first attribute of the stream open received via TLS.
        final String plainText = "<stream:stream xmlns:stream='http://etherx.jabber.org/streams' xmlns=\"jabber:client'>"
                        + "<message from='bob@example.org/x'><body>Hi</body></message><x y='\" ";
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AbstractXMPPConnection connection = connectionType.create(serverSocket, ACCEPT_ALL);
            connection.setReplyTimeout(30_000);
            List<Stanza> processed = new CopyOnWriteArrayList<>();
            connection.addSyncStanzaListener(stanza -> processed.add(stanza), stanza -> true);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.openStream(ScriptedServerConnection.STARTTLS);
                    s.proceedWithTls(sslContext, plainText);
                    s.openStream(ScriptedServerConnection.MECHANISMS);
                });
                connection.connect();
                assertTrue(connection.isSecureConnection());
                assertTrue(processed.isEmpty(), () -> processed.toString());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * TLS is not established before the hostname is verified. Everyone may own a certificate which is trusted.
     *
     * @param connectionType the type of the connection.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ConnectionType.class)
    public void tlsIsNotEstablishedBeforeHostnameIsVerified(ConnectionType connectionType) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final CompletableFuture<Void> verifying = new CompletableFuture<>();
            final CompletableFuture<Void> verified = new CompletableFuture<>();
            AbstractXMPPConnection connection = connectionType.create(serverSocket, (hostname, sslSession) -> {
                verifying.complete(null);
                verified.join();
                return false;
            });
            connection.setReplyTimeout(30_000);
            List<Stanza> processed = new CopyOnWriteArrayList<>();
            connection.addSyncStanzaListener(stanza -> processed.add(stanza), stanza -> true);
            try {
                CompletableFuture<String> sent = new CompletableFuture<>();
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    try {
                        s.establishTls(sslContext);
                        verifying.get(30, TimeUnit.SECONDS);
                        assertFalse(connection.isSecureConnection());
                        assertThrows(NotConnectedException.class, () -> connection.sendStanza(createMessage(connection)));
                        s.sendStreamOpenWithoutFeatures();
                        s.send("<message from='bob@example.org/x'><body>Hi</body></message>");
                        sent.complete(s.readAvailable());
                    } catch (Exception | AssertionError e) {
                        sent.completeExceptionally(e);
                        throw e;
                    } finally {
                        verified.complete(null);
                    }
                });
                assertThrows(SmackException.class, () -> connection.connect());
                assertEquals("", sent.get(30, TimeUnit.SECONDS));
                assertTrue(processed.isEmpty());
                assertFalse(connection.isSecureConnection());
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                verified.complete(null);
                connection.instantShutdown();
            }
        }
    }

    private static FutureTask<ScriptedServerConnection> login(XMPPTCPConnection connection, ServerSocket serverSocket,
                    SSLContext sslContext) throws Exception {
        FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
            s.establishTls(sslContext);
            s.login(SM_ID);
        });
        connection.connect();
        connection.login();
        return server;
    }

    private static void loginAndLoseConnection(XMPPTCPConnection connection, ServerSocket serverSocket,
                    SSLContext sslContext) throws Exception {
        FutureTask<ScriptedServerConnection> server = login(connection, serverSocket, sslContext);
        connection.instantShutdown();
        server.get(30, TimeUnit.SECONDS).close();
        assertTrue(connection.isDisconnectedButSmResumptionPossible());
    }

    private static void assertSentOnceAfterResumption(Message message, XMPPTCPConnection connection,
                    ServerSocket serverSocket, SSLContext sslContext) throws Exception {
        CompletableFuture<String> sent = new CompletableFuture<>();
        FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
            s.establishTls(sslContext);
            s.loginAndResume(SM_ID);
            sent.complete(s.expect(message.getStanzaId()) + s.readAvailable());
        });
        connection.connect();
        connection.login();
        assertTrue(connection.streamWasResumed());
        server.get(30, TimeUnit.SECONDS).close();
        String[] parts = sent.join().split(message.getStanzaId(), -1);
        assertEquals(2, parts.length, () -> sent.join());
    }

    /**
     * Accept a connection, open the stream, run the given script and finally send stream features without STARTTLS.
     *
     * @param serverSocket the server socket.
     * @param script the script.
     * @return a future returning everything the client sent.
     */
    private static CompletableFuture<String> acceptWithoutTls(ServerSocket serverSocket, ScriptedServerConnection.Script script) {
        final CompletableFuture<String> sent = new CompletableFuture<>();
        FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
            try {
                StringBuilder sb = new StringBuilder(s.expect(">"));
                s.sendStreamOpenWithoutFeatures();
                script.run(s);
                sb.append(s.readAvailable());
                try {
                    s.sendFeatures(ScriptedServerConnection.MECHANISMS);
                    sb.append(s.readUntilClosed());
                } catch (SocketException e) {
                    LOGGER.log(Level.FINE, "The client already closed the connection", e);
                }
                s.close();
                sent.complete(sb.toString());
            } catch (Exception | AssertionError e) {
                sent.completeExceptionally(e);
                throw e;
            }
        });
        assertFalse(server.isCancelled());
        return sent;
    }

    private static void assertOnlyStreamOpen(String sent) {
        assertTrue(sent.matches("<stream:stream [^>]*>(</stream:stream>)?"),
                        () -> "Sent before TLS: " + sent.substring(0, Math.min(sent.length(), 1000)));
    }

    private static Message createMessage(AbstractXMPPConnection connection) throws Exception {
        return connection.getStanzaFactory().buildMessageStanza()
                        .to("bob@example.org")
                        .setBody("Hi")
                        .build();
    }

    private static XMPPTCPConnection createXmppTcpConnection(ServerSocket serverSocket, HostnameVerifier hostnameVerifier)
                    throws Exception {
        XMPPTCPConnection connection = new XMPPTCPConnection(
                        configure(XMPPTCPConnectionConfiguration.builder(), serverSocket, hostnameVerifier).build());
        connection.setReplyTimeout(30_000);
        return connection;
    }

    private static <B extends ConnectionConfiguration.Builder<B, ?>> B configure(B builder, ServerSocket serverSocket,
                    HostnameVerifier hostnameVerifier) throws Exception {
        builder.setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.required)
                        .setHostnameVerifier(hostnameVerifier)
                        .setSendPresence(false);
        TLSUtils.acceptAllCertificates(builder);
        return builder;
    }
}
