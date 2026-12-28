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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.carbons.packet.CarbonExtension;
import org.jivesoftware.smackx.forward.packet.Forwarded;
import org.jivesoftware.smackx.muc.MultiUserChat;
import org.jivesoftware.smackx.omemo.element.OmemoElement_VAxolotl;
import org.jivesoftware.smackx.omemo.element.OmemoHeaderElement_VAxolotl;
import org.jivesoftware.smackx.omemo.internal.OmemoDevice;
import org.jivesoftware.smackx.omemo.listener.OmemoMessageListener;
import org.jivesoftware.smackx.omemo.listener.OmemoMucMessageListener;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.JidTestUtil;

public class OmemoReceivedMessagesTest extends SmackTestSuite {

    private static final int MESSAGE_COUNT = 2000;

    private final RecordingOmemoService service = new RecordingOmemoService();

    private DummyConnection connection;

    private OmemoManager omemoManager;

    @Before
    public void setUp() {
        OmemoService.setInstance(service);
        connection = DummyConnection.newConnectedDummyConnection();
        omemoManager = OmemoManager.getInstanceFor(connection, 1);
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

    /**
     * The carbon copies have to be in order in respect to the other messages, and independent of their sender.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test(timeout = 60 * 1000)
    public void carbonCopiesAreProcessedInOrder() throws InterruptedException {
        List<Jid> senders = Arrays.asList(JidTestUtil.FULL_JID_1_RESOURCE_1, JidTestUtil.FULL_JID_2_RESOURCE_1);
        List<String> expected = new ArrayList<>(MESSAGE_COUNT);
        for (int i = 0; i < MESSAGE_COUNT; i++) {
            Message message = createOmemoMessage(i, senders.get(i % senders.size()));
            expected.add(message.getStanzaId());
            if (i % 3 == 0) {
                connection.processStanza(message);
            } else {
                connection.processStanza(createCarbonCopy(message, connection.getUser().asBareJid()));
            }
        }

        assertEquals(expected, service.takeProcessed(MESSAGE_COUNT));
    }

    /**
     * See XEP-0280 § 11.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test(timeout = 60 * 1000)
    public void carbonCopiesOfOtherEntitiesAreIgnored() throws InterruptedException {
        connection.processStanza(createCarbonCopy(createOmemoMessage(1), JidTestUtil.BARE_JID_2));
        connection.processStanza(createCarbonCopy(createOmemoMessage(2), JidTestUtil.FULL_JID_2_RESOURCE_1));
        connection.processStanza(createCarbonCopy(createOmemoMessage(3), null));
        connection.processStanza(createCarbonCopy(createOmemoMessage(4), connection.getUser().asBareJid()));

        assertEquals(Collections.singletonList("message-4"), service.takeProcessed(1));
    }

    @Test(timeout = 60 * 1000)
    public void listenersCanBeStoppedAndResumed() throws InterruptedException {
        BareJid ownJid = connection.getUser().asBareJid();

        omemoManager.stopStanzaAndPEPListeners();
        connection.processStanza(createOmemoMessage(1));
        connection.processStanza(createCarbonCopy(createOmemoMessage(2), ownJid));

        omemoManager.resumeStanzaAndPEPListeners();
        // Must not have an effect.
        omemoManager.resumeStanzaAndPEPListeners();
        connection.processStanza(createOmemoMessage(3));
        connection.processStanza(createCarbonCopy(createOmemoMessage(4), ownJid));
        connection.processStanza(createOmemoMessage(5));

        // Every message has to be processed exactly once, except for the ones received while the listeners were stopped.
        assertEquals(Arrays.asList("message-3", "message-4", "message-5"), service.takeProcessed(3));
    }

    /**
     * The listeners are added and removed by the threads of the user, while Smack invokes them.
     */
    @Test
    public void listenersCanBeRemovedWhileTheyAreInvoked() {
        AtomicInteger invocations = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            omemoManager.addOmemoMessageListener(new OmemoMessageListener() {
                @Override
                public void onOmemoMessageReceived(Stanza stanza, OmemoMessage.Received decryptedMessage) {
                    omemoManager.removeOmemoMessageListener(this);
                    invocations.incrementAndGet();
                }

                @Override
                public void onOmemoCarbonCopyReceived(CarbonExtension.Direction direction, Message carbonCopy,
                                Message wrappingMessage, OmemoMessage.Received decryptedCarbonCopy) {
                }
            });
            omemoManager.addOmemoMucMessageListener(new OmemoMucMessageListener() {
                @Override
                public void onOmemoMucMessageReceived(MultiUserChat muc, Stanza stanza,
                                OmemoMessage.Received decryptedOmemoMessage) {
                    omemoManager.removeOmemoMucMessageListener(this);
                    invocations.incrementAndGet();
                }
            });
        }

        omemoManager.notifyOmemoMessageReceived(null, null);
        omemoManager.notifyOmemoMucMessageReceived(null, null, null);
        assertEquals(6, invocations.get());

        omemoManager.notifyOmemoMessageReceived(null, null);
        omemoManager.notifyOmemoMucMessageReceived(null, null, null);
        assertEquals(6, invocations.get());
    }

    private static Message createCarbonCopy(Message message, Jid from) {
        return StanzaBuilder.buildMessage()
                        .from(from)
                        .addExtension(new CarbonExtension(CarbonExtension.Direction.received, new Forwarded<>(message)))
                        .build();
    }

    private static Message createOmemoMessage(int number) {
        return createOmemoMessage(number, JidTestUtil.FULL_JID_1_RESOURCE_1);
    }

    private static Message createOmemoMessage(int number, Jid from) {
        OmemoHeaderElement_VAxolotl header = new OmemoHeaderElement_VAxolotl(1, Collections.emptyList(), new byte[0]);
        return StanzaBuilder.buildMessage("message-" + number)
                        .from(from)
                        .addExtension(new OmemoElement_VAxolotl(header, null))
                        .build();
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
