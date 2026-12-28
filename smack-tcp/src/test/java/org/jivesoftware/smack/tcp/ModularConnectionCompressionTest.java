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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.MessageBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.stringprep.XmppStringprepException;

/**
 * Tests for stream compression (XEP-0138) with the modular connection.
 */
@Timeout(120)
public class ModularConnectionCompressionTest extends SmackTestSuite {

    private static final String BIND = "<bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'/>";

    private static final String COMPRESSION = "<compression xmlns='http://jabber.org/features/compress'>"
                    + "<method>zlib</method></compression>";

    private static final String COMPRESSED = "<compressed xmlns='http://jabber.org/protocol/compress'/>";

    @Test
    public void streamIsCompressed() throws IOException, SmackException, XMPPException, InterruptedException,
                    ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticate(COMPRESSION + BIND);
                s.expect("</compress>");
                s.send(COMPRESSED);
                s.startCompression();
                s.openStream(BIND);
                s.bind();
            });
            try {
                connection.connect().login();
                assertTrue(connection.isUsingCompression());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
            assertFalse(connection.isUsingCompression());
        }
    }

    /**
     * What another thread sends while compression is negotiated must neither be sent uncompressed after the request, nor
     * ahead of the new stream.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @Test
    public void otherElementsAreHeldBackWhileCompressionIsNegotiated() throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticate(COMPRESSION + BIND);
                s.expect("</compress>");
                connection.sendStanza(MessageBuilder.buildMessage("held-back").to("bob@example.org").build());
                assertEquals("", s.readAvailable());

                s.send(COMPRESSED);
                s.startCompression();
                assertFalse(s.expect("<stream:stream").contains("<message"));
                s.expect(">");
                s.sendStreamOpen(BIND);
                s.expect("id='held-back'");
                s.bind();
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
    @ValueSource(strings = { "<setup-failed/>", "<unsupported-method/>", "<unknown/>", "" })
    public void loginSucceedsIfCompressionIsRefused(String condition) throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.authenticate(COMPRESSION + BIND);
                s.expect("</compress>");
                s.send("<failure xmlns='http://jabber.org/protocol/compress'>" + condition + "</failure>");
                s.bind();
            });
            try {
                connection.connect().login();
                assertFalse(connection.isUsingCompression());
                assertMessagesAreExchanged(connection, server);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static void assertMessagesAreExchanged(ModularXmppClientToServerConnection connection,
                    FutureTask<ScriptedServerConnection> server) throws IOException, SmackException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS);
                        StanzaCollector collector = connection.createStanzaCollector(StanzaTypeFilter.MESSAGE)) {
            connection.sendStanza(MessageBuilder.buildMessage("to-server").to("bob@example.org").build());
            serverConnection.expect("id='to-server'");

            serverConnection.send("<message from='bob@example.org' id='to-client'/>");
            Message message = collector.nextResult(30_000);
            assertNotNull(message);
            assertEquals("to-client", message.getStanzaId());
        }
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket)
                    throws XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration configuration = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false)
                        .setCompressionEnabled(true)
                        .build();
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(configuration);
        connection.setReplyTimeout(30_000);
        return connection;
    }
}
