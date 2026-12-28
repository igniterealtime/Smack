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
package org.jivesoftware.smack.compression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.TimeoutException;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.bind2.Bind2Module;
import org.jivesoftware.smack.bind2.Bind2ModuleDescriptor;
import org.jivesoftware.smack.bind2.element.Bind2Elements;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.compress.packet.Compress;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.sasl.packet.Sasl2Feature;
import org.jivesoftware.smack.sm.StreamManagementModule;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.sm.packet.StreamManagement.StreamManagementFeature;

import org.jivesoftware.smackx.ping.packet.Ping;

import org.igniterealtime.smack.inttest.AbstractSmackSpecificLowLevelIntegrationTest;
import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.TestNotPossibleException;
import org.igniterealtime.smack.inttest.annotations.SmackIntegrationTest;
import org.igniterealtime.smack.inttest.annotations.SpecificationReference;
import org.igniterealtime.smack.inttest.util.SimpleResultSyncPoint;

@SpecificationReference(document = "XEP-0138", version = "2.1")
public class CompressionIntegrationTest extends AbstractSmackSpecificLowLevelIntegrationTest<ModularXmppClientToServerConnection> {

    /**
     * Whether the service supports Bind 2 (XEP-0386), and hence the resource is bound before compression is negotiated.
     */
    private final boolean usesBind2;

    private final boolean supportsInlineResumption;

    @SuppressWarnings("this-escape")
    public CompressionIntegrationTest(SmackIntegrationTestEnvironment environment) throws SmackException, IOException,
                    XMPPException, InterruptedException, TestNotPossibleException, InstantiationException,
                    IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        super(environment, ModularXmppClientToServerConnection.class);
        ModularXmppClientToServerConnection connection = getSpecificUnconnectedConnection();
        try {
            connection.connect();
            Sasl2Feature sasl2Feature = connection.getFeature(Sasl2Feature.class);
            usesBind2 = sasl2Feature != null && sasl2Feature.hasInlineFeature(Bind2Elements.Bind.class);
            supportsInlineResumption = sasl2Feature != null
                            && sasl2Feature.hasInlineFeature(StreamManagementFeature.QNAME);

            // Compression is usually only offered after the authentication.
            connection.login();
            if (!connection.hasFeature(Compress.Feature.QNAME)) {
                throw new TestNotPossibleException("XEP-0138: Stream Compression not offered by service");
            }
        } finally {
            connection.disconnect();
        }
    }

    private ModularXmppClientToServerConnection getUnconnectedConnectionWithCompression() throws SmackException,
                    IOException, XMPPException, InterruptedException, InstantiationException, IllegalAccessException,
                    IllegalArgumentException, InvocationTargetException {
        return getSpecificUnconnectedConnection(builder -> ((ModularXmppClientToServerConnectionConfiguration.Builder) builder)
                        .setCompressionEnabled(true));
    }

    private static void ping(ModularXmppClientToServerConnection connection)
                    throws NoResponseException, XMPPErrorException, NotConnectedException, InterruptedException {
        IQ result = connection.sendIqRequestAndWaitForResponse(new Ping(connection.getXMPPServiceDomain()));
        // The resource must still be bound.
        assertEquals(connection.getUser(), result.getTo());
    }

    @SmackIntegrationTest
    public void testCompression() throws SmackException, IOException, XMPPException, InterruptedException,
                    InstantiationException, IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        ModularXmppClientToServerConnection connection = getUnconnectedConnectionWithCompression();
        try {
            connection.connect().login();

            assertTrue(connection.isUsingCompression(), "Expected " + connection + " to be compressed");
            if (usesBind2) {
                Bind2Module bind2Module = connection.getConnectionModuleFor(Bind2ModuleDescriptor.class);
                assertNotNull(bind2Module.getBind2SuccessResult(), "Expected the resource of " + connection
                                + " to be bound via Bind 2");
            }
            ping(connection);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Test that stream management works if the stream is compressed, and that a compressed stream can be resumed. If it is
     * resumed inline with SASL2, then it is no longer compressed.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws IOException if an I/O error occurred.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws TimeoutException if there was a timeout.
     * @throws TestNotPossibleException if the service does not support stream resumption.
     * @throws InstantiationException if the connection could not be instantiated.
     * @throws IllegalAccessException if there was an illegal access.
     * @throws IllegalArgumentException if there was an illegal argument.
     * @throws InvocationTargetException if the constructor of the connection threw.
     */
    @SmackIntegrationTest
    public void testResumptionOfCompressedStream() throws SmackException, IOException, XMPPException,
                    InterruptedException, TimeoutException, TestNotPossibleException, InstantiationException,
                    IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        ModularXmppClientToServerConnection connection = getUnconnectedConnectionWithCompression();
        StreamManagementModule smModule = connection.getConnectionModuleFor(StreamManagementModuleDescriptor.class);
        try {
            connection.connect().login();
            assertTrue(connection.isUsingCompression(), "Expected " + connection + " to be compressed");
            if (!smModule.isSmResumptionPossible()) {
                throw new TestNotPossibleException("Service does not allow to resume the stream");
            }

            assertStanzasAreAcknowledged(connection, smModule);

            connection.instantShutdown();
            assertFalse(connection.isUsingCompression());

            connection.connect().login();
            if (usesBind2 && supportsInlineResumption) {
                assertTrue(smModule.streamWasResumed(), "Expected the stream of " + connection + " to be resumed");
                assertFalse(connection.isUsingCompression(), "Expected the resumed stream of " + connection
                                + " to not be compressed");
            }
            ping(connection);
            assertStanzasAreAcknowledged(connection, smModule);
        } finally {
            connection.disconnect();
        }
    }

    private void assertStanzasAreAcknowledged(ModularXmppClientToServerConnection connection,
                    StreamManagementModule smModule) throws SmackException, InterruptedException, TimeoutException {
        // By default, an acknowledgement is requested after every message.
        Message message = connection.getStanzaFactory().buildMessageStanza()
                        .to(connection.getUser())
                        .setBody("Test message " + testRunId)
                        .build();
        SimpleResultSyncPoint acknowledged = new SimpleResultSyncPoint();
        smModule.addStanzaIdAcknowledgedListener(message.getStanzaId(), stanza -> acknowledged.signal());
        connection.sendStanza(message);
        assertResult(acknowledged, "Expected the message sent by " + connection + " to be acknowledged");
    }
}
