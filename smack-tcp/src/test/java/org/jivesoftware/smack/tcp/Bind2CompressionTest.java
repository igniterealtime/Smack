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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLContext;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModule;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModuleDescriptor;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.MessageBuilder;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.sm.StreamManagementModule;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.TLSUtils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.stringprep.XmppStringprepException;

/**
 * Tests for stream compression (XEP-0138) if the resource was bound via Bind 2 (XEP-0386).
 */
@Timeout(120)
public class Bind2CompressionTest extends SmackTestSuite {

    private static final String INLINE_FEATURES = "<sm xmlns='urn:xmpp:sm:3'/>"
                    + "<bind xmlns='urn:xmpp:bind:0'><inline><feature var='urn:xmpp:sm:3'/></inline></bind>";

    private static final String BOUND = "<bound xmlns='urn:xmpp:bind:0'/>";

    private static final String SM = "<sm xmlns='urn:xmpp:sm:3'/>";

    private static final String COMPRESSION = "<compression xmlns='http://jabber.org/features/compress'>"
                    + "<method>zlib</method></compression>";

    private static final String COMPRESSED = "<compressed xmlns='http://jabber.org/protocol/compress'/>";

    private static final String PUSHED_MESSAGE = "<message xmlns='jabber:client' from='bob@example.org' id='pushed'/>";

    private static final EntityBareJid BOB = JidCreate.entityBareFromOrThrowUnchecked("bob@example.org");

    private static String features(String features) {
        return "<stream:features>" + features + "</stream:features>";
    }

    /**
     * The stream is compressed after the resource was bound, and stream management is only enabled afterwards, as it
     * depends on the server whether it survives the new stream.
     *
     * @param tls if TLS is used.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     * @throws GeneralSecurityException if the SSL context can not be created.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void streamIsCompressedAfterBind2(boolean tls) throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException, GeneralSecurityException {
        final SSLContext sslContext = tls ? ServerSslContext.create() : null;
        CompletableFuture<String> authenticate = new CompletableFuture<>();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, tls);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                if (tls) {
                    s.establishTls(sslContext);
                }
                authenticate.complete(s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION + SM)));
                s.expect("</compress>");
                s.send(COMPRESSED);
                s.startCompression();
                s.openStream(SM);
                s.enableSm("sm-id");
            });
            try {
                connection.connect().login();
                assertTrue(connection.isUsingCompression());
                assertEquals("alice@example.org/bind2", connection.getUser().toString());
                assertTrue(getSmModule(connection).isSmEnabled());
                assertTrue(authenticate.get(30, TimeUnit.SECONDS).contains("<bind xmlns='urn:xmpp:bind:0'"));
                assertFalse(authenticate.get(30, TimeUnit.SECONDS).contains("<enable"));
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
            assertFalse(connection.isUsingCompression());
        }
    }

    /**
     * As the resource is already bound, the server may send stanzas right after it confirmed the compression, even
     * before the new stream is opened. Prosody does this. The compressed data is potentially read together with the
     * confirmation.
     *
     * @param tls if TLS is used.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     * @throws GeneralSecurityException if the SSL context can not be created.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void compressedDataRightAfterConfirmationIsProcessed(boolean tls) throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException,
                    GeneralSecurityException {
        final SSLContext sslContext = tls ? ServerSslContext.create() : null;
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, tls);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                if (tls) {
                    s.establishTls(sslContext);
                }
                s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION));
                s.expect("</compress>");
                s.sendAndStartCompression(COMPRESSED, PUSHED_MESSAGE + PUSHED_MESSAGE);
                s.openStream("");
            });
            try (StanzaCollector collector = connection.createStanzaCollector(StanzaTypeFilter.MESSAGE)) {
                connection.connect().login();
                assertTrue(connection.isUsingCompression());
                for (int i = 0; i < 2; i++) {
                    Message message = collector.nextResult(30_000);
                    assertNotNull(message);
                    assertEquals("pushed", message.getStanzaId());
                }
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * What is sent by other threads, and the priority elements of the hooks, for example of stream management, must
     * neither be sent uncompressed after the request, nor ahead of the new stream.
     */
    @Test
    public void otherElementsAreHeldBackWhileCompressionIsNegotiated() throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, false);
            PriorityElementModule priorityElementModule = connection.getConnectionModuleFor(
                            PriorityElementModuleDescriptor.class);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION));
                s.expect("</compress>");
                connection.sendStanza(message("queued"));
                connection.sendStanzaNonBlocking(message("queued-non-blocking"));
                priorityElementModule.send(message("priority"));
                assertEquals("", s.readAvailable());

                s.send(COMPRESSED);
                s.startCompression();
                String beforeStreamOpen = s.expect("<stream:stream");
                assertFalse(beforeStreamOpen.contains("<message"), beforeStreamOpen);
                s.expect(">");
                assertEquals("", s.readAvailable());

                s.sendStreamOpen("");
                // Everything that was held back is sent now. The priority element is sent first.
                s.expect("id='priority'");
                s.expect("id='queued'");
                s.expect("id='queued-non-blocking'");
            });
            try {
                connection.connect().login();
                assertTrue(connection.isUsingCompression());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void loginSucceedsWithoutCompression(boolean offered) throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, false);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(offered ? COMPRESSION + SM : SM));
                if (offered) {
                    s.expect("</compress>");
                    connection.sendStanza(message("held-back"));
                    s.send("<failure xmlns='http://jabber.org/protocol/compress'><setup-failed/></failure>");
                    s.expect("id='held-back'");
                }
                s.enableSm("sm-id");
            });
            try {
                connection.connect().login();
                assertFalse(connection.isUsingCompression());
                assertTrue(getSmModule(connection).isSmEnabled());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * There are no stream features after a stream was resumed inline, hence compression is not negotiated. This must
     * also be the case if the server already offered compression before the authentication.
     */
    @Test
    public void inlineResumedStreamIsNotCompressed() throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, false);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION + SM));
                s.expect("</compress>");
                s.send(COMPRESSED);
                s.startCompression();
                s.openStream(SM);
                s.enableSm("sm-id");
            });
            CompletableFuture<Void> connectionLost = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionLost.complete(null);
                }
            });
            try {
                connection.connect().login();
                assertTrue(connection.isUsingCompression());

                server.get(30, TimeUnit.SECONDS).close();
                connectionLost.get(30, TimeUnit.SECONDS);
                assertFalse(connection.isUsingCompression());

                CompletableFuture<String> authenticate = new CompletableFuture<>();
                server = ScriptedServerConnection.accept(serverSocket, s -> authenticate.complete(s.authenticateWithSasl2(
                                INLINE_FEATURES + "</inline></authentication>" + COMPRESSION
                                                + "<authentication xmlns='urn:xmpp:example'><inline>",
                                "<resumed xmlns='urn:xmpp:sm:3' h='0' previd='sm-id'/>", "")));
                connection.connect().login();
                assertTrue(authenticate.get(30, TimeUnit.SECONDS).contains("previd='sm-id'"));
                assertTrue(getSmModule(connection).streamWasResumed());
                assertFalse(connection.isUsingCompression());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the login fails while compression is negotiated, then this must not affect the next connection.
     *
     * @param kind how the negotiation is aborted.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @ValueSource(strings = { "connection-lost", "stream-closed", "no-response" })
    public void connectionIsUsableAfterNegotiationWasAborted(String kind) throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, false);
            connection.setReplyTimeout(2_000);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION));
                s.expect("</compress>");
                switch (kind) {
                case "connection-lost":
                    s.close();
                    break;
                case "stream-closed":
                    s.send("</stream:stream>");
                    break;
                default:
                    break;
                }
            });
            try {
                connection.connect();
                assertThrows(SmackException.class, () -> connection.login());
                server.get(30, TimeUnit.SECONDS);

                final long deadline = System.currentTimeMillis() + 30_000;
                while (connection.isConnected()) {
                    assertTrue(System.currentTimeMillis() < deadline, "The connection was not shut down");
                    Thread.sleep(10);
                }
                assertThrows(NotConnectedException.class, () -> connection.sendStanza(message("disconnected")));
                server.get(30, TimeUnit.SECONDS).close();

                connection.setReplyTimeout(30_000);
                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.authenticateWithSasl2(INLINE_FEATURES, BOUND, features(COMPRESSION));
                    s.expect("</compress>");
                    s.send(COMPRESSED);
                    s.startCompression();
                    s.openStream("");
                });
                connection.connect().login();
                assertTrue(connection.isUsingCompression());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static Message message(String id) {
        return MessageBuilder.buildMessage(id).to(BOB).build();
    }

    private static StreamManagementModule getSmModule(ModularXmppClientToServerConnection connection) {
        return connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
    }

    private static void assertMessagesAreExchanged(ModularXmppClientToServerConnection connection,
                    FutureTask<ScriptedServerConnection> server) throws IOException, NotConnectedException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS);
                        StanzaCollector collector = connection.createStanzaCollector(StanzaTypeFilter.MESSAGE)) {
            connection.sendStanza(message("to-server"));
            serverConnection.expect("id='to-server'");

            serverConnection.send("<message from='bob@example.org' id='to-client'/>");
            Message message = collector.nextResult(30_000);
            assertNotNull(message);
            assertEquals("to-client", message.getStanzaId());
        }
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket, boolean tls)
                    throws XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(tls ? SecurityMode.required : SecurityMode.disabled)
                        .setHostnameVerifier((hostname, sslSession) -> true)
                        .setSendPresence(false)
                        .setCompressionEnabled(true);
        if (tls) {
            TLSUtils.acceptAllCertificates(builder);
        }
        builder.addModule(new PriorityElementModuleDescriptor());
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(30_000);
        return connection;
    }

    private static final class PriorityElementModuleDescriptor
                    extends ModularXmppClientToServerConnectionModuleDescriptor {
        @Override
        protected Set<Class<? extends StateDescriptor>> getStateDescriptors() {
            return Collections.emptySet();
        }

        @Override
        protected PriorityElementModule constructXmppConnectionModule(
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            return new PriorityElementModule(this, connectionInternal);
        }
    }

    /**
     * A module which sends priority elements.
     */
    private static final class PriorityElementModule
                    extends ModularXmppClientToServerConnectionModule<PriorityElementModuleDescriptor> {

        private final Queue<TopLevelStreamElement> priorityElements = new ConcurrentLinkedQueue<>();

        private PriorityElementModule(PriorityElementModuleDescriptor moduleDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(moduleDescriptor, connectionInternal);
            connectionInternal.addOutgoingElementHook(new OutgoingElementHook() {
                @Override
                public boolean hasPriorityElement() {
                    return !priorityElements.isEmpty();
                }

                @Override
                public TopLevelStreamElement pollPriorityElement() {
                    return priorityElements.poll();
                }
            });
        }

        private void send(TopLevelStreamElement element) {
            priorityElements.add(element);
            connectionInternal.notifyAboutNewOutgoingElements();
        }
    }
}
