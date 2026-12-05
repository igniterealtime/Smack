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
package org.jivesoftware.smack.sm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.bind2.Bind2ModuleDescriptor;
import org.jivesoftware.smack.bind2.element.Bind2Elements;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.fast.FastModuleDescriptor;
import org.jivesoftware.smack.filter.AndFilter;
import org.jivesoftware.smack.filter.FromMatchesFilter;
import org.jivesoftware.smack.filter.MessageWithBodiesFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.sasl.packet.Sasl2Feature;
import org.jivesoftware.smack.sasl.sasl2.Sasl2ModuleDescriptor;
import org.jivesoftware.smack.sm.packet.StreamManagement.StreamManagementFeature;

import org.igniterealtime.smack.inttest.AbstractSmackSpecificLowLevelIntegrationTest;
import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.TestNotPossibleException;
import org.igniterealtime.smack.inttest.annotations.SmackIntegrationTest;
import org.igniterealtime.smack.inttest.util.SimpleResultSyncPoint;

import org.jxmpp.jid.EntityFullJid;

public class ModularStreamManagementIntegrationTest extends AbstractSmackSpecificLowLevelIntegrationTest<ModularXmppClientToServerConnection> {

    @SuppressWarnings("this-escape")
    public ModularStreamManagementIntegrationTest(SmackIntegrationTestEnvironment environment) throws Exception {
        super(environment, ModularXmppClientToServerConnection.class);
        ModularXmppClientToServerConnection connection = getSpecificUnconnectedConnection();
        try {
            connection.connect().login();
            StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
            if (smModule == null) {
                throw new TestNotPossibleException("Stream Management module not part of the connection");
            }
            if (!smModule.isSmAvailable()) {
                throw new TestNotPossibleException("XEP-0198: Stream Management not supported by service");
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Get a connection which authenticates and binds its resource as specified in RFC 6120, and not via SASL2
     * (XEP-0388) and Bind 2 (XEP-0386).
     *
     * @return an unconnected connection.
     */
    private ModularXmppClientToServerConnection getUnconnectedConnectionWithoutSasl2()
                    throws NoResponseException, XMPPErrorException, NotConnectedException, InterruptedException {
        return getSpecificUnconnectedConnection(builder -> {
            var modularBuilder = (ModularXmppClientToServerConnectionConfiguration.Builder) builder;
            modularBuilder.removeModule(FastModuleDescriptor.class);
            modularBuilder.removeModule(Bind2ModuleDescriptor.class);
            modularBuilder.removeModule(Sasl2ModuleDescriptor.class);
        });
    }

    /**
     * Test that the stream is resumed after the connection was terminated without closing the stream, and that the
     * messages which were sent while the connection was disconnected are delivered after the resumption.
     *
     * @param conTwo the connection which receives the messages.
     * @throws Exception if an exception occurs.
     */
    @SmackIntegrationTest
    public void testStreamResumption(ModularXmppClientToServerConnection conTwo) throws Exception {
        ModularXmppClientToServerConnection conOne = getUnconnectedConnectionWithoutSasl2();
        StreamManagementModule smModule = conOne.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

        conOne.connect().login();
        try {
            assertTrue(smModule.isSmEnabled(), "Expected stream management to be enabled for " + conOne);
            if (!smModule.isSmResumptionPossible()) {
                throw new TestNotPossibleException("Service does not allow to resume the stream");
            }

            sendWhileConnectedAndDisconnected(conOne, conTwo, smModule, true);
        } finally {
            conOne.disconnect();
        }
    }

    /**
     * Test that the messages which were sent while the connection was disconnected are delivered after the connection
     * was established again. This test uses a connection with the default modules, which means that the connection
     * uses SASL2 (XEP-0388) and Bind 2 (XEP-0386) if the service supports it. In this case, the stream can only be
     * resumed inline with SASL2. If the service does not support this, then a new stream is established, via which the
     * messages are sent again.
     *
     * @param conTwo the connection which receives the messages.
     * @throws Exception if an exception occurs.
     */
    @SmackIntegrationTest
    public void testMessagesAreDeliveredAfterReconnect(ModularXmppClientToServerConnection conTwo) throws Exception {
        ModularXmppClientToServerConnection conOne = getSpecificUnconnectedConnection();
        StreamManagementModule smModule = conOne.getConnectionModuleFor(StreamManagementModuleDescriptor.class);

        conOne.connect();
        // Note that the features which are announced prior the authentication have to be inspected before login.
        Sasl2Feature sasl2Feature = conOne.getFeature(Sasl2Feature.class);
        final boolean usesSasl2 = sasl2Feature != null;
        final boolean usesBind2 = usesSasl2 && sasl2Feature.hasInlineFeature(Bind2Elements.Bind.class);
        final boolean inlineResumption = usesSasl2
                        && sasl2Feature.hasInlineFeature(StreamManagementFeature.QNAME);
        // If the resource is bound via Bind 2, then the stream can only be resumed inline with SASL2.
        final boolean expectResumption = inlineResumption || !usesBind2;

        conOne.login();
        try {
            assertTrue(smModule.isSmEnabled(), "Expected stream management to be enabled for " + conOne);
            // Stanzas can only be sent while the connection is disconnected if the stream is resumable. Note that this
            // is also required if we do not expect the stream to be resumed.
            if (!smModule.isSmResumptionPossible()) {
                throw new TestNotPossibleException("Service does not allow to resume the stream");
            }

            sendWhileConnectedAndDisconnected(conOne, conTwo, smModule, expectResumption);
        } finally {
            conOne.disconnect();
        }
    }

    private void sendWhileConnectedAndDisconnected(ModularXmppClientToServerConnection conOne,
                    ModularXmppClientToServerConnection conTwo, StreamManagementModule smModule,
                    boolean expectResumption) throws Exception {
        final String body1 = "Hi, what's up? " + testRunId;
        final String body2 = "Hi, what's up? I've been just instantly shutdown " + testRunId;
        final String body3 = "Hi, what's up? I've been just reconnected " + testRunId;

        final StanzaCollector collector = conTwo.createStanzaCollector(new AndFilter(
                        MessageWithBodiesFilter.INSTANCE,
                        FromMatchesFilter.createBare(conOne.getUser())));

        try {
            Message message1 = buildMessage(body1, conOne, conTwo);
            SimpleResultSyncPoint message1Acknowledged = new SimpleResultSyncPoint();
            smModule.addStanzaIdAcknowledgedListener(message1.getStanzaId(),
                            stanza -> message1Acknowledged.signal());
            conOne.sendStanza(message1);
            assertMessageWithBodyReceived(body1, collector, conTwo.getUser());
            // Wait until the server acknowledged the message. Otherwise, if the stream is not resumed, the message
            // would be sent again after the reconnect, and hence would be received a second time.
            assertResult(message1Acknowledged, timeout,
                            "Expected the message '" + body1 + "' sent by " + conOne + " to be acknowledged");

            conOne.instantShutdown();
            assertFalse(conOne.isConnected());
            if (expectResumption) {
                assertTrue(smModule.isDisconnectedButSmResumptionPossible(),
                                "Expected the stream of " + conOne + " to be resumable after an instant shutdown");
            }

            // Send a message while the connection is disconnected.
            send(body2, conOne, conTwo);

            // Reconnect with XEP-0198.
            conOne.connect().login();
            assertTrue(smModule.isSmEnabled(), "Expected stream management to be enabled for " + conOne + " after reconnect");
            if (expectResumption) {
                assertTrue(smModule.streamWasResumed(), "Expected the stream of " + conOne + " to be resumed");
            }
            assertMessageWithBodyReceived(body2, collector, conTwo.getUser());

            send(body3, conOne, conTwo);
            assertMessageWithBodyReceived(body3, collector, conTwo.getUser());
        } finally {
            collector.cancel();
        }
    }

    private static void send(String messageString, AbstractXMPPConnection from, XMPPConnection to)
                    throws NotConnectedException, InterruptedException {
        Message message = buildMessage(messageString, from, to);
        from.sendStanza(message);
    }

    private static Message buildMessage(String messageString, AbstractXMPPConnection from, XMPPConnection to) {
        return from.getStanzaFactory().buildMessageStanza()
                        .to(to.getUser())
                        .setBody(messageString)
                        .build();
    }

    private static void assertMessageWithBodyReceived(String body, StanzaCollector collector, EntityFullJid recipient) throws InterruptedException {
        Message message = collector.nextResult();
        assertNotNull(message, "Expected '" + recipient + "' to receive a message stanza with body '" + body + "', but it didn't receive the message stanza at all.");
        assertEquals(body, message.getBody(), "Expected '" + recipient + "'to receive a message stanza with a specific body, but it received a message stanza with a different body.");
    }
}
