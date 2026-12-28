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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.StreamErrorException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.SimpleIQ;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.sm.StreamManagementException;
import org.jivesoftware.smack.sm.StreamManagementModule;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;

/**
 * Tests Stream Management (XEP-0198) of the modular connection against a scripted server.
 */
public class ModularStreamManagementTest extends SmackTestSuite {

    private static final long TIMEOUT_MILLIS = 30_000;

    private static final String SM_NAMESPACE = "urn:xmpp:sm:3";

    private static final String BIND_FEATURE = "<bind xmlns='" + ScriptedXmppServerStream.BIND_NAMESPACE + "'/>";

    private static final String SM_FEATURE = "<sm xmlns='" + SM_NAMESPACE + "'/>";

    private static final String JID = "alice@example.org/resource";

    private static final String ENABLE = "<enable xmlns='" + SM_NAMESPACE + "' resume='true'/>";

    private static final String ACK_REQUEST = "<r xmlns='" + SM_NAMESPACE + "'/>";

    /**
     * The SASL2 feature of a server which allows to resume the stream inline, and to enable stream management inline
     * with the resource binding of Bind 2.
     */
    private static final String SASL2_FEATURE_WITH_INLINE_SM = "<authentication xmlns='urn:xmpp:sasl:2'>"
                    + "<mechanism>ANONYMOUS</mechanism>"
                    + "<inline>"
                    + SM_FEATURE
                    + "<bind xmlns='urn:xmpp:bind:0'><inline><feature var='" + SM_NAMESPACE + "'/></inline></bind>"
                    + "</inline>"
                    + "</authentication>";

    private static final String SASL2_AUTHENTICATE_REGEX = "<authenticate xmlns='urn:xmpp:sasl:2' mechanism='ANONYMOUS'>.*?</authenticate>";

    private static final String SASL2_SUCCESS_START = "<success xmlns='urn:xmpp:sasl:2'>"
                    + "<authorization-identifier>" + JID + "</authorization-identifier>";

    @Test
    public void stanzasAreAcknowledged() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            assertFalse(smModule.isSmEnabled());

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                assertTrue(smModule.isSmAvailable());
                assertTrue(smModule.isSmEnabled());
                assertTrue(smModule.isSmResumptionPossible());
                assertFalse(smModule.streamWasResumed());
                assertEquals(600, smModule.getMaxSmResumptionTime());

                // The server acknowledges a stanza of the client.
                CompletableFuture<Stanza> acknowledged = new CompletableFuture<>();
                smModule.addStanzaAcknowledgedListener(acknowledged::complete);
                Message message = message("first");
                connection.sendStanza(message);
                server.expect("<message [^>]*id='first'.*?</message>");
                // The default request acknowledgement predicate requests an acknowledgement for every message.
                server.expectString(ACK_REQUEST);
                server.send("<a xmlns='" + SM_NAMESPACE + "' h='1'/>");
                assertEquals(message, acknowledged.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

                // The client acknowledges a stanza of the server.
                server.send("<message from='example.org' id='from-server'><body>Hi</body></message>" + ACK_REQUEST);
                server.expectString("<a xmlns='" + SM_NAMESPACE + "' h='1'/>");

                // If the connection is disconnected orderly, then a final acknowledgement is sent and the stream
                // management session ends.
                FutureTask<Void> disconnect = run(() -> {
                    connection.disconnect();
                    return null;
                });
                server.expectString("<a xmlns='" + SM_NAMESPACE + "' h='1'/>");
                server.expectString("</stream:stream>");
                server.send("</stream:stream>");
                disconnect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                assertFalse(smModule.isSmEnabled());
                assertFalse(smModule.isSmResumptionPossible());
                assertThrows(NotConnectedException.class, () -> connection.sendStanza(message("after-disconnect")));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @Test
    public void streamIsResumedAfterConnectionLoss() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            ResumedListener resumedListener = new ResumedListener();
            connection.addConnectionListener(resumedListener);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertEquals(false, resumedListener.resumed);

                // The server receives the message, but the connection is lost before it could acknowledge it.
                connection.sendStanza(message("first"));
                server.expect("<message [^>]*id='first'.*?</message>");
                server.send("<message from='example.org' id='from-server'><body>Hi</body></message>");
                waitFor(() -> connection.getLastStanzaReceived() > 0, "the message of the server to be received");
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");
            assertFalse(connection.isConnected());
            assertFalse(smModule.isSmEnabled());

            // Stanzas can still be sent.
            connection.sendStanza(message("second"));

            login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                // The client handled the one stanza the server sent.
                server.expectString("<resume xmlns='" + SM_NAMESPACE + "' h='1' previd='sm-id-1'/>");
                // The server did not handle the first message.
                server.send("<resumed xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");

                // Both messages are sent (again), followed by an acknowledgement request.
                server.expect("<message [^>]*id='first'.*?</message>");
                server.expect("<message [^>]*id='second'.*?</message>");
                server.expectString(ACK_REQUEST);

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isAuthenticated());
                assertTrue(smModule.isSmEnabled());
                assertTrue(smModule.streamWasResumed());
                assertFalse(smModule.isDisconnectedButSmResumptionPossible());
                assertEquals(true, resumedListener.resumed);
                assertEquals(JID, connection.getUser().toString());
                // No resource was bound, as the resource of the resumed stream is still bound.
                assertFalse(server.hasReceived(ScriptedXmppServerStream.BIND_NAMESPACE));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @Test
    public void unacknowledgedStanzasAreSentAgainIfResumptionFails() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            ResumedListener resumedListener = new ResumedListener();
            connection.addConnectionListener(resumedListener);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                connection.sendStanza(message("first"));
                server.expect("<message [^>]*id='first'.*?</message>");
                connection.sendStanza(message("second"));
                server.expect("<message [^>]*id='second'.*?</message>");
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");
            connection.sendStanza(message("third"));

            login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                server.expectString("<resume xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");
                // The server can not resume the stream, but it handled the first message.
                server.send("<failed xmlns='" + SM_NAMESPACE + "' h='1'>"
                                + "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                                + "</failed>");

                // The client establishes a new stream instead.
                server.bindResource(JID);
                server.expectString(ENABLE);
                server.send("<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-2' resume='true'/>");

                // The messages which were not handled by the server are sent again.
                server.expect("<message [^>]*id='second'.*?</message>");
                server.expect("<message [^>]*id='third'.*?</message>");
                server.expectString(ACK_REQUEST);
                assertFalse(server.hasReceived("id='first'"));

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(smModule.isSmEnabled());
                assertFalse(smModule.streamWasResumed());
                assertEquals(false, resumedListener.resumed);

                // The stanzas which were sent again are acknowledged by the new stream management session.
                CompletableFuture<Stanza> acknowledged = new CompletableFuture<>();
                smModule.addStanzaAcknowledgedListener(acknowledged::complete);
                server.send("<a xmlns='" + SM_NAMESPACE + "' h='2'/>");
                assertEquals("second", acknowledged.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).getStanzaId());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the user disconnects the connection while it is disconnected but resumable, then the stream is no longer
     * resumed and no further stanzas are accepted. The stanzas which have not been acknowledged are sent again once
     * the user logs in again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void disconnectWhileDisconnectedButResumableEndsSession() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                connection.sendStanza(message("first"));
                server.expect("<message [^>]*id='first'.*?</message>");
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");
            connection.sendStanza(message("second"));

            connection.disconnect();
            assertFalse(smModule.isDisconnectedButSmResumptionPossible());
            assertFalse(smModule.isSmResumptionPossible());
            assertThrows(NotConnectedException.class, () -> connection.sendStanza(message("third")));

            login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                // The client does not try to resume the stream, it establishes a new one.
                server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                server.bindResource(JID);
                server.expectString(ENABLE);
                server.send("<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-2' resume='true'/>");

                // The messages which were not acknowledged are sent again.
                server.expect("<message [^>]*id='first'.*?</message>");
                server.expect("<message [^>]*id='second'.*?</message>");
                server.expectString(ACK_REQUEST);

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(smModule.isSmEnabled());
                assertFalse(smModule.streamWasResumed());
                assertFalse(server.hasReceived("<resume"));
                assertFalse(server.hasReceived("id='third'"));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A stanza which is sent after the connection got connected again, but before its stream was resumed, must not be
     * sent via the stream right away, as the stream is not even authenticated at this point. Instead, like a stanza
     * which is sent while the connection is disconnected, it is sent once the stream got resumed.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaSentPriorResumptionIsSentAfterResumption() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

            FutureTask<Void> connect = run(() -> {
                connection.connect();
                return null;
            });
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.openStream("<mechanisms xmlns='" + ScriptedXmppServerStream.SASL_NAMESPACE + "'>"
                                + "<mechanism>ANONYMOUS</mechanism></mechanisms>");
                connect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isConnected());

                // The connection is connected, but the stream was not resumed yet.
                connection.sendStanza(message("prior-resumption"));

                login = run(() -> {
                    connection.login();
                    return null;
                });
                server.expect("<auth [^>]*mechanism='ANONYMOUS'[^>]*>");
                server.send("<success xmlns='" + ScriptedXmppServerStream.SASL_NAMESPACE + "'/>");
                server.openStream(BIND_FEATURE + SM_FEATURE);
                server.expectString("<resume xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");
                // The message was not sent so far.
                assertFalse(server.hasReceived("id='prior-resumption'"));
                server.send("<resumed xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");

                server.expect("<message [^>]*id='prior-resumption'.*?</message>");
                server.expectString(ACK_REQUEST);

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(smModule.streamWasResumed());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * While there is a resumable stream, the stanzas which are sent after the connection got connected, and before it
     * logged in, are kept back until the stream got resumed, see
     * {@link #stanzaSentPriorResumptionIsSentAfterResumption()}. This also affects stanzas which are meant to be sent
     * prior the authentication, like the requests of in-band registration. The user can end the stream management
     * session by disconnecting the connection while it is disconnected. A stanza which is sent after the connection got
     * connected is then sent right away.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaIsSentPriorLoginIfSessionWasEndedBeforeConnecting() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

            // End the stream management session.
            connection.disconnect();
            assertFalse(smModule.isDisconnectedButSmResumptionPossible());

            FutureTask<Void> connect = run(() -> {
                connection.connect();
                return null;
            });
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.openStream("<mechanisms xmlns='" + ScriptedXmppServerStream.SASL_NAMESPACE + "'>"
                                + "<mechanism>ANONYMOUS</mechanism></mechanisms>");
                connect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isConnected());

                // The connection is connected, but not logged in. The request is sent via the unauthenticated stream.
                IQ registrationRequest = new SimpleIQ("query", "jabber:iq:register") { };
                connection.sendStanza(registrationRequest);
                server.expectString("<query xmlns='jabber:iq:register'/>");

                // The login establishes a new stream, as there is no stream management session to resume.
                login = run(() -> {
                    connection.login();
                    return null;
                });
                server.expect("<auth [^>]*mechanism='ANONYMOUS'[^>]*>");
                server.send("<success xmlns='" + ScriptedXmppServerStream.SASL_NAMESPACE + "'/>");
                server.openStream(BIND_FEATURE + SM_FEATURE);
                server.bindResource(JID);
                server.expectString(ENABLE);
                assertFalse(server.hasReceived("<resume"));
                server.send("<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-2' resume='true' max='600'/>");

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertFalse(smModule.streamWasResumed());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The stanzas of the thread which performs the login, like the request to bind a resource, have to be sent even
     * if there is a resumable stream, for which the module accepts the stanzas of other threads as long as the stream
     * of the connection is not established.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void loginSucceedsIfServerNoLongerSupportsStreamManagement() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                connection.sendStanza(message("first"));
                server.expect("<message [^>]*id='first'.*?</message>");
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

            login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                // The server does not announce stream management any more, so the stream is not resumed.
                server.connectAndAuthenticate(BIND_FEATURE);
                server.bindResource(JID);

                // The message which was not acknowledged is sent again via the new stream.
                server.expect("<message [^>]*id='first'.*?</message>");

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isAuthenticated());
                assertFalse(smModule.isSmEnabled());
                assertFalse(server.hasReceived(SM_NAMESPACE));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Stream management is enabled inline with the resource binding of Bind 2 (XEP-0386), and the stream is resumed
     * inline with the authentication via SASL2 (XEP-0388), if the server supports this.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamManagementIsEnabledAndStreamIsResumedInline() throws Exception {
        final String sasl2Feature = SASL2_FEATURE_WITH_INLINE_SM;
        final String authenticateRegex = SASL2_AUTHENTICATE_REGEX;
        final String inlineEnableRegex = "<bind xmlns='urn:xmpp:bind:0'>.*<enable xmlns='" + SM_NAMESPACE + "' resume='true'/></bind>";
        final String successStart = SASL2_SUCCESS_START;

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            ResumedListener resumedListener = new ResumedListener();
            connection.addConnectionListener(resumedListener);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.openStream(sasl2Feature);

                String authenticate = server.expect(authenticateRegex).group();
                // Stream management is requested as part of the bind request. There is no stream to resume.
                assertTrue(Pattern.compile(inlineEnableRegex).matcher(authenticate).find(), authenticate);
                assertFalse(authenticate.contains("<resume"), authenticate);

                server.send(successStart
                                + "<bound xmlns='urn:xmpp:bind:0'>"
                                + "<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-1' resume='true'/>"
                                + "</bound>"
                                + "</success>"
                                // The stream features of the authenticated stream follow the success element.
                                + "<stream:features>" + SM_FEATURE + "</stream:features>");

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isAuthenticated());
                assertEquals(JID, connection.getUser().toString());
                assertTrue(smModule.isSmEnabled());
                assertTrue(smModule.isSmResumptionPossible());
                assertEquals(false, resumedListener.resumed);

                connection.sendStanza(message("first"));
                server.expect("<message [^>]*id='first'.*?</message>");
                server.expectString(ACK_REQUEST);
                // Stream management was not requested again after it was enabled inline.
                assertEquals(1, server.countReceived(ENABLE));
            }

            waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");
            connection.sendStanza(message("second"));

            login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.openStream(sasl2Feature);

                String authenticate = server.expect(authenticateRegex).group();
                // The resumption of the stream is requested, together with a new stream if the resumption fails.
                assertTrue(authenticate.contains("<resume xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>"),
                                authenticate);
                assertTrue(Pattern.compile(inlineEnableRegex).matcher(authenticate).find(), authenticate);

                // Note that no stream features follow the success element if the stream was resumed.
                server.send(successStart
                                + "<resumed xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>"
                                + "</success>");

                server.expect("<message [^>]*id='first'.*?</message>");
                server.expect("<message [^>]*id='second'.*?</message>");
                server.expectString(ACK_REQUEST);

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isAuthenticated());
                assertTrue(smModule.isSmEnabled());
                assertTrue(smModule.isSmAvailable());
                assertTrue(smModule.streamWasResumed());
                assertEquals(true, resumedListener.resumed);
                assertEquals(JID, connection.getUser().toString());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Stream management is supported by the server if it was enabled inline, even if the server does not announce it in
     * the stream features which follow the authentication, as it is already enabled. This is what Prosody does.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamManagementIsAvailableIfEnabledInlineAndNoLongerAnnounced() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.openStream(SASL2_FEATURE_WITH_INLINE_SM);
                server.expect(SASL2_AUTHENTICATE_REGEX);
                server.send(SASL2_SUCCESS_START
                                + "<bound xmlns='urn:xmpp:bind:0'>"
                                + "<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-1' resume='true'/>"
                                + "</bound>"
                                + "</success>"
                                + "<stream:features/>");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                assertTrue(smModule.isSmEnabled());
                assertTrue(smModule.isSmAvailable());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server accepted the authentication, but the results of the inline stream management requests can not be
     * applied, then login() fails. The server considers the stream as authenticated, hence it can not be used for
     * another attempt to log in, and the connection is shut down. The stanzas of the earlier session are kept.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsShutDownIfResultOfInlineRequestCanNotBeApplied() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            try {
                FutureTask<Void> login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.openStream(SASL2_FEATURE_WITH_INLINE_SM);
                    server.expect(SASL2_AUTHENTICATE_REGEX);
                    server.send(SASL2_SUCCESS_START
                                    + "<bound xmlns='urn:xmpp:bind:0'>"
                                    + "<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-1' resume='true'/>"
                                    + "</bound>"
                                    + "</success>"
                                    + "<stream:features>" + SM_FEATURE + "</stream:features>");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                    // A stanza which the server does not acknowledge.
                    connection.sendStanza(message("first"));
                    server.expect("<message [^>]*id='first'.*?</message>");
                }

                waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

                FutureTask<Void> failingLogin = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.openStream(SASL2_FEATURE_WITH_INLINE_SM);
                    String authenticate = server.expect(SASL2_AUTHENTICATE_REGEX).group();
                    assertTrue(authenticate.contains("<resume"), authenticate);

                    // The server can not resume the stream, and its 'enabled' element for the new stream is invalid:
                    // it claims that the stream is resumable, but lacks the ID of the stream management session.
                    server.send(SASL2_SUCCESS_START
                                    + "<failed xmlns='" + SM_NAMESPACE + "'>"
                                    + "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                                    + "</failed>"
                                    + "<bound xmlns='urn:xmpp:bind:0'>"
                                    + "<enabled xmlns='" + SM_NAMESPACE + "' resume='true'/>"
                                    + "</bound>"
                                    + "</success>"
                                    + "<stream:features>" + SM_FEATURE + "</stream:features>");

                    ExecutionException exception = assertThrows(ExecutionException.class,
                                    () -> failingLogin.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
                    assertTrue(exception.getCause() instanceof SmackException.SmackMessageException,
                                    "Unexpected cause: " + exception.getCause());
                    // The connection was shut down, so that it can be connected again.
                    assertFalse(connection.isConnected());
                    // The TCP connection of the stream, which the server considers authenticated, was closed.
                    server.expectEndOfStream();
                }

                login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.openStream(SASL2_FEATURE_WITH_INLINE_SM);
                    String authenticate = server.expect(SASL2_AUTHENTICATE_REGEX).group();
                    // The session of the first stream was not resumed, hence it is not resumed any more.
                    assertFalse(authenticate.contains("<resume"), authenticate);
                    server.send(SASL2_SUCCESS_START
                                    + "<bound xmlns='urn:xmpp:bind:0'>"
                                    + "<enabled xmlns='" + SM_NAMESPACE + "' id='sm-id-2' resume='true'/>"
                                    + "</bound>"
                                    + "</success>"
                                    + "<stream:features>" + SM_FEATURE + "</stream:features>");

                    // The stanza of the first session is sent again via the new stream.
                    server.expect("<message [^>]*id='first'.*?</message>");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                    assertTrue(connection.isAuthenticated());
                    assertTrue(smModule.isSmEnabled());
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server does not respond to the request to enable stream management, then the login fails after the
     * server accepted the authentication. The connection is shut down, as the stream can not be used for another
     * attempt to log in, and can be connected again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsShutDownIfEnableRequestIsNotAnswered() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            final long replyTimeout = connection.getReplyTimeout();
            try {
                FutureTask<Void> failingLogin = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                    server.bindResource(JID);
                    // The server answers everything but the request to enable stream management, so the wait for that
                    // response runs into a timeout: the short one, unless the wait started before the short timeout
                    // was set, which only makes the test slower. A wait for an earlier response either started before,
                    // and uses the timeout from before, or it starts with the short timeout while its response is
                    // already sent.
                    connection.setReplyTimeout(500);
                    server.expectString(ENABLE);

                    ExecutionException exception = assertThrows(ExecutionException.class,
                                    () -> failingLogin.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
                    assertTrue(exception.getCause() instanceof SmackException.NoResponseException,
                                    "Unexpected cause: " + exception.getCause());
                    assertFalse(connection.isConnected());
                    // The TCP connection of the stream, which the server considers authenticated, was closed.
                    server.expectEndOfStream();
                }
                connection.setReplyTimeout(replyTimeout);

                FutureTask<Void> login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    loginAndEnableStreamManagement(server, "sm-id-1");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                    assertTrue(connection.isAuthenticated());
                    assertTrue(smModule.isSmEnabled());
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server does not respond to the request to resume the stream, then the login fails after the server
     * accepted the authentication, and the connection is shut down. The stream management session stays resumable,
     * hence the next login resumes the stream.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void sessionStaysResumableIfResumeRequestIsNotAnswered() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            final String resume = "<resume xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>";
            final long replyTimeout = connection.getReplyTimeout();
            try {
                FutureTask<Void> login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    loginAndEnableStreamManagement(server, "sm-id-1");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                    // A stanza which the server does not acknowledge.
                    connection.sendStanza(message("first"));
                    server.expect("<message [^>]*id='first'.*?</message>");
                }

                waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

                FutureTask<Void> failingLogin = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                    // The server answers everything but the request to resume the stream, so the wait for that response
                    // runs into a timeout: the short one, unless the wait started before the short timeout was set,
                    // which only makes the test slower. A wait for an earlier response either started before, and uses
                    // the timeout from before, or it starts with the short timeout while its response is already sent.
                    connection.setReplyTimeout(500);
                    server.expectString(resume);

                    ExecutionException exception = assertThrows(ExecutionException.class,
                                    () -> failingLogin.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
                    assertTrue(exception.getCause() instanceof SmackException.NoResponseException,
                                    "Unexpected cause: " + exception.getCause());
                    assertFalse(connection.isConnected());
                    assertTrue(smModule.isDisconnectedButSmResumptionPossible());
                    // The TCP connection of the stream, which the server considers authenticated, was closed.
                    server.expectEndOfStream();
                }
                connection.setReplyTimeout(replyTimeout);

                login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                    server.expectString(resume);
                    // The server did not handle the message.
                    server.send("<resumed xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");
                    server.expect("<message [^>]*id='first'.*?</message>");

                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                    assertTrue(connection.isAuthenticated());
                    assertTrue(smModule.streamWasResumed());
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server terminates the stream with a stream error in response to the request to resume the stream, then
     * the stream management session ends, as otherwise every further attempt to log in would fail the same way. The
     * login fails after the server accepted the authentication, but the connection is shut down by the thread which
     * reported the stream error, and not by the thread which logs in. Otherwise the stream management module would
     * not learn about the stream error. The unacknowledged stanzas of the session are sent again via the next stream.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorInResponseToResumeRequestEndsSession() throws Exception {
        resumeRequestIsAnsweredWithConnectionError("<stream:error>"
                        + "<internal-server-error xmlns='urn:ietf:params:xml:ns:xmpp-streams'/></stream:error>",
                        StreamErrorException.class, true);
    }

    /**
     * If the server responds to the request to resume the stream that it resumed another stream, then the stream
     * management state is no longer in sync with the one of the server. The session ends and its unacknowledged
     * stanzas are dropped. As for a stream error, the connection is shut down by the thread which reported the error.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void resumedWithWrongIdInResponseToResumeRequestEndsSession() throws Exception {
        resumeRequestIsAnsweredWithConnectionError("<resumed xmlns='" + SM_NAMESPACE + "' h='0' previd='another-sm-id'/>",
                        StreamManagementException.class, false);
    }

    private static void resumeRequestIsAnsweredWithConnectionError(String response,
                    Class<? extends Exception> connectionErrorClass, boolean stanzaIsSentAgain) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            try {
                FutureTask<Void> login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    loginAndEnableStreamManagement(server, "sm-id-1");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                    // A stanza which the server does not acknowledge.
                    connection.sendStanza(message("first"));
                    server.expect("<message [^>]*id='first'.*?</message>");
                }

                waitFor(() -> smModule.isDisconnectedButSmResumptionPossible(), "the connection loss to be noticed");

                FutureTask<Void> failingLogin = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                    server.expectString("<resume xmlns='" + SM_NAMESPACE + "' h='0' previd='sm-id-1'/>");
                    server.send(response);

                    ExecutionException exception = assertThrows(ExecutionException.class,
                                    () -> failingLogin.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
                    Throwable cause = exception.getCause();
                    assertTrue(cause instanceof SmackException.SmackWrappedException, "Unexpected cause: " + cause);
                    assertTrue(connectionErrorClass.isInstance(cause.getCause()),
                                    "Unexpected connection error: " + cause.getCause());
                    // The thread which reported the connection error shuts the connection down, which ends the
                    // session, so the stream is not resumed any more.
                    waitFor(() -> !smModule.isDisconnectedButSmResumptionPossible(), "the session to end");
                    waitFor(() -> !connection.isConnected(), "the connection to be shut down");
                }

                login = connectAndLogin(connection);
                try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                    loginAndEnableStreamManagement(server, "sm-id-2");
                    login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                    assertTrue(smModule.isSmEnabled());

                    // A stanza of the previous session which is sent again is sent ahead of this one.
                    connection.sendStanza(message("second"));
                    server.expect("<message [^>]*id='second'.*?</message>");
                    assertEquals(stanzaIsSentAgain, server.hasReceived("id='first'"));
                    assertFalse(server.hasReceived("<resume"));
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server does not acknowledge the stanzas of the client, then the client stops sending further stanzas
     * once the maximum number of unacknowledged stanzas is reached, until the server acknowledged some.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void noFurtherStanzasAreSentWhileTooManyAreUnacknowledged() throws Exception {
        final int maxUnacknowledgedStanzas = 1024;
        final int messageCount = maxUnacknowledgedStanzas + 200;

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                loginAndEnableStreamManagement(server, "sm-id-1");
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                // Only request acknowledgements if it is required.
                smModule.removeAllRequestAckPredicates();

                // Note that this thread blocks once the outgoing queue of the connection is full.
                CompletableFuture<Thread> stanzaAboveMaximumQueued = new CompletableFuture<>();
                FutureTask<Void> sender = run(() -> {
                    for (int i = 1; i <= messageCount; i++) {
                        connection.sendStanza(message("message-" + i));
                        if (i == maxUnacknowledgedStanzas + 1) {
                            stanzaAboveMaximumQueued.complete(Thread.currentThread());
                        }
                    }
                    return null;
                });

                // An acknowledgement is requested at the high water mark, which the server does not answer.
                server.expectString(ACK_REQUEST);
                // And another one once the maximum is reached.
                server.expect("<message [^>]*id='message-" + maxUnacknowledgedStanzas + "'.*?</message>");
                server.expectString(ACK_REQUEST);

                // The first stanza above the maximum is now in the outgoing queue of the connection.
                Thread senderThread = stanzaAboveMaximumQueued.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                // Let the client answer two acknowledgement requests, one after the other. The answers are sent even
                // though no further stanzas are sent. And the client asks for the next element to send after it wrote
                // the first answer, which is before it reads the second request. Hence a stanza which is not
                // withheld would be sent ahead of the second answer.
                final String ackAnswer = "<a xmlns='" + SM_NAMESPACE + "' h='0'/>";
                server.send(ACK_REQUEST);
                server.expectString(ackAnswer);
                server.send(ACK_REQUEST);
                server.expectString(ackAnswer);
                assertFalse(server.hasReceived("id='message-" + (maxUnacknowledgedStanzas + 1) + "'"));

                // The sender eventually blocks, because the outgoing queue is full.
                waitFor(() -> senderThread.getState() == Thread.State.WAITING,
                                "the sender to block on the full outgoing queue");
                assertFalse(sender.isDone());

                // The server acknowledges all stanzas it received.
                server.send("<a xmlns='" + SM_NAMESPACE + "' h='" + maxUnacknowledgedStanzas + "'/>");

                server.expect("<message [^>]*id='message-" + messageCount + "'.*?</message>");
                sender.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @Test
    public void loginSucceedsIfServerDoesNotEnableStreamManagement() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket, builder -> { });
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                server.bindResource(JID);
                server.expectString(ENABLE);
                server.send("<failed xmlns='" + SM_NAMESPACE + "'>"
                                + "<internal-server-error xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                                + "</failed>");

                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertTrue(connection.isAuthenticated());
                assertFalse(smModule.isSmEnabled());

                // No acknowledgement is requested for the message.
                connection.sendStanza(message("first"));
                connection.sendStanza(message("second"));
                server.expect("<message [^>]*id='second'.*?</message>");
                assertFalse(server.hasReceived(ACK_REQUEST));
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @Test
    public void streamManagementIsNotEnabledIfDisabledOrNotSupported() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // The server supports stream management, but it is disabled.
            ModularXmppClientToServerConnection connection = createConnection(serverSocket,
                            builder -> builder.setEnabled(false));
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            assertFalse(smModule.isStreamManagementEnabled());

            FutureTask<Void> login = connectAndLogin(connection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
                server.bindResource(JID);
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                assertTrue(smModule.isSmAvailable());
                assertFalse(smModule.isSmEnabled());
                assertFalse(server.hasReceived(SM_NAMESPACE));
            } finally {
                connection.instantShutdown();
            }

            // Stream management is enabled, but the server does not support it.
            ModularXmppClientToServerConnection secondConnection = createConnection(serverSocket, builder -> { });
            smModule = secondConnection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

            login = connectAndLogin(secondConnection);
            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate(BIND_FEATURE);
                server.bindResource(JID);
                login.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

                assertFalse(smModule.isSmAvailable());
                assertFalse(smModule.isSmEnabled());
                assertFalse(server.hasReceived(SM_NAMESPACE));
            } finally {
                secondConnection.instantShutdown();
            }
        }
    }

    private static void loginAndEnableStreamManagement(ScriptedXmppServerStream server, String smId) throws Exception {
        server.connectAndAuthenticate(BIND_FEATURE + SM_FEATURE);
        server.bindResource(JID);
        server.expectString(ENABLE);
        server.send("<enabled xmlns='" + SM_NAMESPACE + "' id='" + smId + "' resume='true' max='600'/>");
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket,
                    Consumer<StreamManagementModuleDescriptor.Builder> smConfiguration) throws Exception {
        ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false);
        StreamManagementModuleDescriptor.Builder smBuilder = configurationBuilder.with(
                        StreamManagementModuleDescriptor.Builder.class);
        smConfiguration.accept(smBuilder);
        smBuilder.buildModule();
        return new ModularXmppClientToServerConnection(configurationBuilder.build());
    }

    private static Message message(String id) {
        return StanzaBuilder.buildMessage(id).setBody(id).build();
    }

    private static FutureTask<Void> connectAndLogin(ModularXmppClientToServerConnection connection) {
        return run(() -> {
            connection.connect();
            connection.login();
            return null;
        });
    }

    private static <V> FutureTask<V> run(Callable<V> callable) {
        FutureTask<V> futureTask = new FutureTask<>(callable);
        Thread thread = new Thread(futureTask, "ModularStreamManagementTest Client");
        thread.setDaemon(true);
        thread.start();
        return futureTask;
    }

    private static void waitFor(Supplier<Boolean> condition, String waitFor) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (!condition.get()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Timeout while waiting for " + waitFor);
            }
            Thread.sleep(10);
        }
    }

    private static final class ResumedListener implements ConnectionListener {
        private volatile Boolean resumed;

        @Override
        public void authenticated(XMPPConnection connection, boolean resumed) {
            this.resumed = resumed;
        }
    }
}
