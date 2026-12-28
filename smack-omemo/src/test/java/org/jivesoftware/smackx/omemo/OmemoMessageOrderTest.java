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
package org.jivesoftware.smackx.omemo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.carbons.packet.CarbonExtension;
import org.jivesoftware.smackx.forward.packet.Forwarded;
import org.jivesoftware.smackx.omemo.element.OmemoElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoHeaderElement_VAxolotl;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.jxmpp.jid.JidTestUtil;

public class OmemoMessageOrderTest extends SmackTestSuite {

    private static final int MESSAGE_COUNT = 2000;

    private final RecordingOmemoService service = new RecordingOmemoService();

    private AuthenticatedDummyConnection connection;

    @Before
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        OmemoService.setInstance(service);
        connection = new AuthenticatedDummyConnection();
        connection.connect();
        connection.login();
        connection.callAuthenticatedListeners();
        OmemoManager.getInstanceFor(connection, 1);
    }

    @After
    public void tearDown() {
        // Other tests expect that there is no service.
        OmemoService.resetInstance();
        connection.disconnect();
    }

    @Test(timeout = 60 * 1000)
    public void messagesAreProcessedInOrder() throws InterruptedException {
        List<String> expected = new ArrayList<>(MESSAGE_COUNT);
        for (int i = 0; i < MESSAGE_COUNT; i++) {
            Message message = createOmemoMessage(i);
            expected.add(message.getStanzaId());
            connection.processStanza(message);
        }

        assertEquals(expected, service.takeProcessed(MESSAGE_COUNT));
    }

    @Test(timeout = 60 * 1000)
    public void carbonCopiesAreProcessedInOrder() throws InterruptedException {
        List<String> expected = new ArrayList<>(MESSAGE_COUNT);
        for (int i = 0; i < MESSAGE_COUNT; i++) {
            Message carbonCopy = createOmemoMessage(i);
            expected.add(carbonCopy.getStanzaId());
            Message wrappingMessage = StanzaBuilder.buildMessage()
                            .from(connection.getUser().asBareJid())
                            .addExtension(new CarbonExtension(CarbonExtension.Direction.received, new Forwarded<>(carbonCopy)))
                            .build();
            connection.processStanza(wrappingMessage);
        }

        assertEquals(expected, service.takeProcessed(MESSAGE_COUNT));
    }

    private static Message createOmemoMessage(int number) {
        OmemoHeaderElement_VAxolotl header = new OmemoHeaderElement_VAxolotl(1, Collections.emptyList(), new byte[0]);
        return StanzaBuilder.buildMessage("message-" + number)
                        .from(JidTestUtil.FULL_JID_1_RESOURCE_1)
                        .addExtension(new OmemoElement_VAxolotl(header, null))
                        .build();
    }

    /**
     * DummyConnection does not call the authenticated listeners, but CarbonManager relies on them.
     */
    private static final class AuthenticatedDummyConnection extends DummyConnection {
        void callAuthenticatedListeners() {
            // Pretend that the stream was resumed, so that the listeners do not query the server.
            callConnectionAuthenticatedListener(true);
        }
    }

    /**
     * An OmemoService which does not decrypt the messages, but records the order in which it was asked to do so.
     */
    private static final class RecordingOmemoService
                    extends OmemoService<Object, Object, Object, Object, Object, Object, Object, Object, Object> {

        private final BlockingQueue<String> processed = new LinkedBlockingQueue<>();

        List<String> takeProcessed(int count) throws InterruptedException {
            List<String> result = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String stanzaId = processed.poll(10, TimeUnit.SECONDS);
                assertNotNull("Only " + i + " messages were processed", stanzaId);
                result.add(stanzaId);
            }
            return result;
        }

        @Override
        public void onOmemoMessageStanzaReceived(Stanza stanza, OmemoManager.LoggedInOmemoManager managerGuard) {
            processed.add(stanza.getStanzaId());
        }

        @Override
        public void onOmemoCarbonCopyReceived(CarbonExtension.Direction direction, Message carbonCopy,
                        Message wrappingMessage, OmemoManager.LoggedInOmemoManager managerGuard) {
            processed.add(carbonCopy.getStanzaId());
        }

        @Override
        protected OmemoStore<Object, Object, Object, Object, Object, Object, Object, Object, Object> createDefaultOmemoStoreBackend() {
            return null;
        }

        @Override
        protected OmemoRatchet<Object, Object, Object, Object, Object, Object, Object, Object, Object> instantiateOmemoRatchet(
                        OmemoManager manager,
                        OmemoStore<Object, Object, Object, Object, Object, Object, Object, Object, Object> store) {
            return null;
        }

        @Override
        protected void processBundle(OmemoManager omemoManager, Object contactsBundle, OmemoDevice contactsDevice) {
        }
    }
}
