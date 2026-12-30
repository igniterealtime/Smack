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
package org.jivesoftware.smackx.ox_im;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotLoggedInException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.util.XmlStringBuilder;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpSelf;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener.Reason;
import org.jivesoftware.smackx.ox.listener.SigncryptElementReceivedListener;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests the verification of received OpenPGP messages, as required by XEP-0373 § 3.2. The messages are encrypted to Bob,
 * and claim to be from Alice.
 */
@Timeout(120)
public class OxMessageVerificationTest extends SmackTestSuite {

    private static final String BODY = "Hello World!";

    @TempDir
    private Path directory;

    private User alice;
    private User bob;
    private User mallory;

    private final BlockingQueue<SigncryptElement> receivedByBob = new LinkedBlockingQueue<>();

    @BeforeEach
    public void setUp() throws Exception {
        alice = new User("alice");
        bob = new User("bob");
        mallory = new User("mallory");

        alice.learnKeysOf(bob);
        bob.learnKeysOf(alice);
        mallory.learnKeysOf(bob);

        OXInstantMessagingManager.getInstanceFor(bob.connection).addOxMessageListener(
                        (sender, originalMessage, signcryptElement, openPgpMessage) -> receivedByBob.add(signcryptElement));
    }

    @Test
    public void messageSignedBySenderIsAccepted() throws Exception {
        for (Jid outerTo : new Jid[] { bob.jid, bob.connection.getUser(), null }) {
            bob.connection.processStanza(messageFromAlice(alice, bob.jid, outerTo));

            SigncryptElement received = receivedByBob.poll(30, TimeUnit.SECONDS);
            assertEquals(BODY, getBody(received));
        }
    }

    @Test
    public void messageSignedBySomeoneElseIsIgnored() throws Exception {
        assertIsIgnored(messageFromAlice(mallory, bob.jid, bob.jid), Reason.NOT_SIGNED_BY_SENDER);
    }

    /**
     * The application is told about the message, hence it is not logged.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void ignoredMessageIsReportedToListener() throws InterruptedException, IOException, PGPException {
        BlockingQueue<Object> failures = new LinkedBlockingQueue<>();
        bob.openPgpManager.addOpenPgpMessageFailedListener((sender, message, reason, openPgpMessage, cause) ->
                        failures.addAll(Arrays.asList(sender, message, reason, openPgpMessage)));

        Message forged = messageFromAlice(mallory, bob.jid, bob.jid);
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.ALL)) {
            bob.connection.processStanza(forged);
            assertEquals(alice.jid, failures.poll(30, TimeUnit.SECONDS));
            assertEquals(forged, failures.poll(30, TimeUnit.SECONDS));
            assertEquals(Reason.NOT_SIGNED_BY_SENDER, failures.poll(30, TimeUnit.SECONDS));
            assertFalse(((OpenPgpMessage) failures.poll(30, TimeUnit.SECONDS)).isVerified());

            // Once this message is received, the previous one is completely processed.
            bob.connection.processStanza(messageFromAlice(alice, bob.jid, bob.jid));
            assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
            assertTrue(receivedByBob.isEmpty());
            assertTrue(failures.isEmpty());
            assertEquals(0, counter.getCount());
        }
    }

    /**
     * The providers of the application must not get the content of unverified messages.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     * @throws NotLoggedInException if the connection is not authenticated.
     * @throws XmlPullParserException if the content is invalid.
     * @throws OpenPgpException if a message can not be decrypted.
     */
    @Test
    public void contentIsParsedAfterSignatureIsChecked()
                    throws InterruptedException, IOException, PGPException, NotLoggedInException, XmlPullParserException,
                    OpenPgpException {
        AtomicInteger parsedElements = new AtomicInteger();
        ExtensionElement probe = new ExtensionElement() {
            @Override
            public String getElementName() {
                return "probe";
            }

            @Override
            public String getNamespace() {
                return "urn:smack:test:probe";
            }

            @Override
            public XmlStringBuilder toXML(XmlEnvironment enclosingNamespace) {
                return new XmlStringBuilder(this).closeEmptyElement();
            }
        };
        ProviderManager.addExtensionProvider(probe.getElementName(), probe.getNamespace(),
                        new ExtensionElementProvider<ExtensionElement>() {
                            @Override
                            public ExtensionElement parse(XmlPullParser parser, int initialDepth,
                                            XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
                                            throws IOException, XmlPullParserException {
                                parsedElements.incrementAndGet();
                                ParserUtils.forwardToEndTagOfDepth(parser, initialDepth);
                                return probe;
                            }
                        });
        try {
            Message forged = message(alice, mallory, bob.jid, bob.jid, probe);
            assertIsIgnored(forged, Reason.NOT_SIGNED_BY_SENDER);
            assertEquals(0, parsedElements.get());

            OpenPgpMessage message = bob.openPgpManager.decryptOpenPgpElement(OpenPgpElement.fromStanza(forged),
                            alice.jid);
            assertEquals(OpenPgpMessage.State.signcrypt, message.getState());
            assertEquals(0, parsedElements.get());

            assertInstanceOf(SigncryptElement.class, message.getOpenPgpContentElement());
            assertEquals(1, parsedElements.get());
        } finally {
            ProviderManager.removeExtensionProvider(probe.getElementName(), probe.getNamespace());
        }
    }

    @Test
    public void decryptAndVerifyChecksSignerAndRecipient()
                    throws IOException, NotLoggedInException, PGPException, OpenPgpException, XmlPullParserException {
        BareJid carol = JidCreate.entityBareFrom("carol@example.org");

        OpenPgpMessage message = decryptAndVerify(alice, messageFromAlice(alice, bob.jid, bob.jid));
        assertEquals(BODY, getBody((SigncryptElement) message.getOpenPgpContentElement()));
        assertThrows(OpenPgpException.class, () -> decryptAndVerify(alice, messageFromAlice(mallory, bob.jid, bob.jid)));
        assertThrows(OpenPgpException.class, () -> decryptAndVerify(alice, messageFromAlice(alice, carol, bob.jid)));

        // Another client of Bob sent this message.
        Message ownMessage = message(bob, bob, carol, carol, BODY);
        message = decryptAndVerify(bob, ownMessage);
        assertEquals(BODY, getBody((SigncryptElement) message.getOpenPgpContentElement()));
        assertThrows(OpenPgpException.class, () -> decryptAndVerify(bob, messageFromAlice(alice, bob.jid, bob.jid)));
    }

    private OpenPgpMessage decryptAndVerify(User sender, Message message)
                    throws IOException, NotLoggedInException, OpenPgpException, XmlPullParserException {
        return OXInstantMessagingManager.getInstanceFor(bob.connection).decryptAndVerify(
                        OpenPgpElement.fromStanza(message), sender.jid);
    }

    /**
     * Alice sent the message to Carol, who forwards it to Bob.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void messageForSomeoneElseIsIgnored() throws Exception {
        assertIsIgnored(messageFromAlice(alice, JidCreate.entityBareFrom("carol@example.org"), bob.jid),
                        Reason.NOT_ADDRESSED_TO_US);
    }

    /**
     * XEP-0374 § 3.2 only recommends to add a body with a note for clients which do not support OpenPGP.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void messageWithoutBodyIsAccepted() throws InterruptedException, IOException, PGPException {
        for (Message.Type type : new Message.Type[] { Message.Type.normal, Message.Type.chat }) {
            for (Jid from : new Jid[] { alice.connection.getUser(), alice.jid }) {
                bob.connection.processStanza(messageFromAliceWithoutBody(type, from, BODY));
                assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
            }
        }
    }

    @Test
    public void messageOfOtherTypeIsIgnored() throws InterruptedException, IOException, PGPException {
        Jid from = alice.connection.getUser();
        for (Message.Type type : new Message.Type[] { Message.Type.error, Message.Type.groupchat, Message.Type.headline }) {
            bob.connection.processStanza(messageFromAliceWithoutBody(type, from, "Ignored"));
        }
        bob.connection.processStanza(messageFromAliceWithoutBody(Message.Type.chat, from, BODY));

        assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
    }

    private Message messageFromAliceWithoutBody(Message.Type type, Jid from, String text)
                    throws IOException, PGPException {
        return StanzaBuilder.buildMessage()
                        .ofType(type)
                        .from(from)
                        .to(bob.jid)
                        .addExtension(OpenPgpElement.fromStanza(message(alice, alice, bob.jid, bob.jid, text)))
                        .build();
    }

    /**
     * Bob is offline while Alice and Carol send him messages, and receives all of them at once after the login.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void simultaneousMessagesAreReceivedInOrder() throws Exception {
        User carol = new User("carol");
        carol.learnKeysOf(bob);
        bob.learnKeysOf(carol);

        List<String> bodies = new ArrayList<>();
        List<Message> messages = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String body = "Message " + i;
            bodies.add(body);
            messages.add(message(alice, alice, bob.jid, bob.jid, body));
            messages.add(message(carol, carol, bob.jid, bob.jid, body));
        }

        Map<BareJid, List<String>> receivedBodies = new ConcurrentHashMap<>();
        CountDownLatch allReceived = new CountDownLatch(messages.size());
        OXInstantMessagingManager.getInstanceFor(bob.connection).addOxMessageListener(
                        (sender, originalMessage, signcryptElement, openPgpMessage) -> {
                            receivedBodies.computeIfAbsent(sender, jid -> new CopyOnWriteArrayList<>())
                                            .add(getBody(signcryptElement));
                            allReceived.countDown();
                        });

        for (Message message : messages) {
            bob.connection.processStanza(message);
        }

        assertTrue(allReceived.await(30, TimeUnit.SECONDS), () -> "Only received " + receivedBodies);
        assertEquals(bodies, receivedBodies.get(alice.jid));
        assertEquals(bodies, receivedBodies.get(carol.jid));
    }

    /**
     * The server considers the messages to be delivered, hence it would not send them again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void waitingMessagesAreReceivedIfConnectionIsLost() throws Exception {
        CountDownLatch connectionLost = new CountDownLatch(1);
        OXInstantMessagingManager.getInstanceFor(bob.connection).addOxMessageListener(
                        (sender, originalMessage, signcryptElement, openPgpMessage) -> {
                            try {
                                connectionLost.await();
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            }
                        });

        CountDownLatch allWaiting = new CountDownLatch(3);
        waitForOpenPgpManager(allWaiting);

        for (int i = 0; i < 3; i++) {
            bob.connection.processStanza(message(alice, alice, bob.jid, bob.jid, "Message " + i));
        }
        assertEquals("Message 0", getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        assertTrue(allWaiting.await(30, TimeUnit.SECONDS));

        bob.connection.disconnect();
        connectionLost.countDown();
        assertEquals("Message 1", getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        assertEquals("Message 2", getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
    }

    /**
     * After a stream was resumed, the server immediately sends the messages again that got lost. The thread that performs the
     * login may not have noticed the resumption yet.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void messageIsReceivedBeforeLoginIsFinished()
                    throws SmackException, XMPPException, InterruptedException, IOException, PGPException {
        // The user is already known, like the one of the resumed stream.
        DummyConnection connection = new DummyConnection("bob", "password", "example.org");
        connection.connect();
        assertFalse(connection.isAuthenticated());
        assertEquals(bob.jid, connection.getUser().asEntityBareJid());

        OpenPgpManager.getInstanceFor(connection).setOpenPgpProvider(bob.openPgpManager.getOpenPgpProvider());
        OXInstantMessagingManager.getInstanceFor(connection).addOxMessageListener(
                        (sender, originalMessage, signcryptElement, openPgpMessage) -> receivedByBob.add(signcryptElement));

        connection.processStanza(messageFromAlice(alice, bob.jid, bob.jid));
        assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
    }

    /**
     * The application removes the provider while a message waits for its turn.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void waitingMessageIsReceivedIfProviderIsRemoved() throws InterruptedException, IOException, PGPException {
        CountDownLatch providerRemoved = new CountDownLatch(1);
        OXInstantMessagingManager.getInstanceFor(bob.connection).addOxMessageListener(
                        (sender, originalMessage, signcryptElement, openPgpMessage) -> {
                            try {
                                providerRemoved.await();
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            }
                        });

        CountDownLatch isWaiting = new CountDownLatch(2);
        waitForOpenPgpManager(isWaiting);
        for (int i = 0; i < 2; i++) {
            bob.connection.processStanza(message(alice, alice, bob.jid, bob.jid, "Message " + i));
        }
        assertEquals("Message 0", getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        assertTrue(isWaiting.await(30, TimeUnit.SECONDS));

        bob.openPgpManager.setOpenPgpProvider(null);
        providerRemoved.countDown();
        assertEquals("Message 1", getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
    }

    @Test
    public void listenerIsUnregistered() throws InterruptedException, IOException, PGPException {
        List<SigncryptElement> received = new CopyOnWriteArrayList<>();
        SigncryptElementReceivedListener listener = (sender, originalMessage, signcryptElement, openPgpMessage) ->
                        received.add(signcryptElement);
        bob.openPgpManager.registerSigncryptReceivedListener(listener);
        bob.openPgpManager.unregisterSigncryptElementReceivedListener(listener);

        bob.connection.processStanza(messageFromAlice(alice, bob.jid, bob.jid));
        bob.connection.processStanza(messageFromAlice(alice, bob.jid, bob.jid));
        for (int i = 0; i < 2; i++) {
            assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        }
        // The first message was completely processed before the second one.
        assertTrue(received.isEmpty());
    }

    @Test
    public void throwingListenerDoesNotStopTheOthers() throws InterruptedException, IOException, PGPException {
        List<Integer> invocations = new CopyOnWriteArrayList<>();
        CountDownLatch allInvoked = new CountDownLatch(4);
        for (int i = 0; i < 2; i++) {
            int listener = i;
            OXInstantMessagingManager.getInstanceFor(bob.connection).addOxMessageListener(
                            (sender, originalMessage, signcryptElement, openPgpMessage) -> {
                                invocations.add(listener);
                                allInvoked.countDown();
                                throw new IllegalStateException("Thrown by the test");
                            });
        }
        for (int i = 2; i < 4; i++) {
            int listener = i;
            bob.openPgpManager.registerSigncryptReceivedListener(
                            (sender, originalMessage, signcryptElement, openPgpMessage) -> {
                                invocations.add(listener);
                                allInvoked.countDown();
                                throw new IllegalStateException("Thrown by the test");
                            });
        }

        Message message = messageFromAlice(alice, bob.jid, bob.jid);
        bob.connection.processStanza(message);
        assertTrue(allInvoked.await(30, TimeUnit.SECONDS), () -> "Only invoked " + invocations);
    }

    /**
     * The application verifies the messages of Mallory with keys that are not in the store.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void contactOfApplicationIsUsed() throws InterruptedException, IOException, PGPException {
        Message message = message(mallory, mallory, bob.jid, bob.jid, BODY);
        // Nobody answers the attempt to fetch the keys.
        assertIsIgnored(message, Reason.DECRYPTION_FAILED);

        PGPPublicKeyRingCollection keys = mallory.self.getAnnouncedPublicKeys();
        for (boolean areAnnounced : new boolean[] { true, false }) {
            bob.setContacts((jid, store) -> new OpenPgpContact(jid, store) {
                @Override
                public PGPPublicKeyRingCollection getAnnouncedPublicKeys() {
                    return areAnnounced ? keys : null;
                }

                @Override
                public PGPPublicKeyRingCollection getAnyPublicKeys() {
                    return keys;
                }

                @Override
                public void updateKeys(XMPPConnection connection) {
                }
            });
            bob.connection.processStanza(message);
            assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        }
    }

    /**
     * A defect of the store of the application must not stop the messages that follow.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void throwingStoreDoesNotStopNextMessage() throws InterruptedException, IOException, PGPException {
        AtomicInteger invocations = new AtomicInteger();
        bob.setContacts((jid, store) -> {
            if (invocations.getAndIncrement() == 0) {
                throw new IllegalStateException("Thrown by the test");
            }
            return new OpenPgpContact(jid, store);
        });

        Message message = messageFromAlice(alice, bob.jid, bob.jid);
        List<LogRecord> records = assertIsIgnored(message, Reason.PROVIDER_ERROR);
        assertInstanceOf(IllegalStateException.class, records.get(0).getThrown());

        bob.connection.processStanza(message);
        assertEquals(BODY, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        assertEquals(2, invocations.get());
        assertTrue(receivedByBob.isEmpty());
    }

    @Test
    public void messagesAreReceivedInOrderIfContactsAreNotCached() throws InterruptedException, IOException, PGPException {
        bob.setContacts(OpenPgpContact::new);

        List<Message> messages = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            messages.add(message(alice, alice, bob.jid, bob.jid, "Message " + i));
        }
        for (Message message : messages) {
            bob.connection.processStanza(message);
        }
        for (int i = 0; i < messages.size(); i++) {
            assertEquals("Message " + i, getBody(receivedByBob.poll(30, TimeUnit.SECONDS)));
        }
    }

    /**
     * The server answers with an error if the sender never published a key.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void messageOfSenderWithoutKeysIsDecrypted() throws Exception {
        bob.connection.setReplyTimeout(30 * 1000);
        OpenPgpElement element = OpenPgpElement.fromStanza(message(mallory, mallory, bob.jid, bob.jid, BODY));
        FutureTask<OpenPgpMessage> decryption = new FutureTask<>(() -> bob.openPgpManager.decryptOpenPgpElement(element,
                        mallory.jid));
        new Thread(decryption).start();

        while (!decryption.isDone()) {
            TopLevelStreamElement sentElement = bob.connection.getSentPacket(1);
            if (sentElement instanceof IQ && ((IQ) sentElement).isRequestIQ()) {
                bob.connection.processStanza(IQ.createErrorResponse((IQ) sentElement, StanzaError.Condition.item_not_found));
            }
        }

        OpenPgpMessage message = decryption.get();
        assertEquals(BODY, getBody((SigncryptElement) message.getOpenPgpContentElement()));
        assertFalse(message.isVerified());
    }

    /**
     * Count down once a message was processed by the listener of the OpenPgpManager of Bob.
     *
     * @param messages the number of messages.
     */
    private void waitForOpenPgpManager(CountDownLatch messages) {
        // This listener is invoked after the one of OpenPgpManager.
        bob.connection.addSyncStanzaListener(stanza -> messages.countDown(), StanzaTypeFilter.MESSAGE);
    }

    private static String getBody(SigncryptElement signcryptElement) {
        return signcryptElement.<Message.Body>getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE).getMessage();
    }

    /**
     * PGPainless uses unchecked exceptions to report malformed messages.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void malformedMessageIsReported() throws Exception {
        // A key is a valid sequence of OpenPGP packets, but not a valid OpenPGP message.
        byte[] key = alice.self.getAnnouncedPublicKeys().iterator().next().getEncoded();

        assertIsNotDecrypted(messageFromAlice(key), PGPException.class);
    }

    /**
     * Some malformed messages cause an {@link IOException}, which must not be mistaken for invalid XML.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void truncatedMessageIsReported() throws Exception {
        OpenPgpElement element = OpenPgpElement.fromStanza(messageFromAlice(alice, bob.jid, bob.jid));
        byte[] message = Base64.decode(element.getEncryptedBase64MessageContent());

        assertIsNotDecrypted(messageFromAlice(Arrays.copyOf(message, message.length - 30)), IOException.class);
    }

    /**
     * The sender chooses the number of signatures, hence this must not cause any further warnings.
     *
     * @throws InterruptedException if the thread is interrupted.
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void unknownSignaturesDoNotCauseWarnings() throws InterruptedException, IOException, PGPException {
        try (LogRecordCounter warnings = LogRecordCounter.attachTo(PainlessOpenPgpProvider.class, Level.WARNING)) {
            assertIsIgnored(messageFromAlice(mallory, bob.jid, bob.jid), Reason.NOT_SIGNED_BY_SENDER);
            assertEquals(0, warnings.getCount());
        }
    }

    /**
     * There must be a single warning per message, as everybody can send such messages. The reason is logged at a lower level.
     *
     * @param message the message.
     * @param cause the type of the exception that PainlessOpenPgpProvider had thrown.
     * @throws InterruptedException if the thread is interrupted.
     */
    private void assertIsNotDecrypted(Message message, Class<? extends Exception> cause) throws InterruptedException {
        List<LogRecord> records = assertIsIgnored(message, Reason.DECRYPTION_FAILED);

        assertInstanceOf(OpenPgpException.class, records.get(0).getThrown());
        assertInstanceOf(cause, records.get(0).getThrown().getCause());
    }

    private List<LogRecord> assertIsIgnored(Message message, Reason reason) throws InterruptedException {
        List<LogRecord> records;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.FINE)) {
            bob.connection.processStanza(message);

            // The message is processed asynchronously, and the listeners would be invoked instead of logging a warning.
            do {
                assertNull(receivedByBob.poll(20, TimeUnit.MILLISECONDS));
                records = counter.getRecords();
            } while (records.isEmpty() || !Level.WARNING.equals(records.get(records.size() - 1).getLevel()));
        }
        assertTrue(receivedByBob.isEmpty());

        // This is the only warning, and it has no stack trace.
        for (LogRecord record : records.subList(0, records.size() - 1)) {
            assertEquals(Level.FINE, record.getLevel());
        }
        LogRecord warning = records.get(records.size() - 1);
        assertNull(warning.getThrown());
        assertEquals("Ignoring OpenPGP message from " + message.getFrom().asBareJid() + ": " + reason, warning.getMessage());
        return records;
    }

    private Message messageFromAlice(byte[] openPgpMessage) {
        return StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .from(alice.connection.getUser())
                        .to(bob.jid)
                        .setBody("This message is encrypted")
                        .addExtension(new OpenPgpElement(Base64.encodeToString(openPgpMessage)))
                        .build();
    }

    private Message messageFromAlice(User signer, Jid signedTo, Jid outerTo) throws IOException, PGPException {
        return message(alice, signer, signedTo, outerTo, BODY);
    }

    private Message message(User sender, User signer, Jid signedTo, Jid outerTo, String body)
                    throws IOException, PGPException {
        return message(sender, signer, signedTo, outerTo, new Message.Body(null, body));
    }

    private Message message(User sender, User signer, Jid signedTo, Jid outerTo, ExtensionElement... payloadElements)
                    throws IOException, PGPException {
        List<ExtensionElement> payload = Arrays.asList(payloadElements);
        SigncryptElement signcryptElement = new SigncryptElement(Collections.singleton(signedTo), payload);
        Set<OpenPgpContact> recipients = Collections.singleton(signer.openPgpManager.getOpenPgpContact(bob.jid));
        // Do not use OXInstantMessagingManager, as it does not allow to choose the signed recipients.
        PainlessOpenPgpProvider provider = (PainlessOpenPgpProvider) signer.openPgpManager.getOpenPgpProvider();

        return StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .from(sender.connection.getUser())
                        .to(outerTo)
                        .setBody("This message is encrypted")
                        .addExtension(provider.signAndEncrypt(signcryptElement, signer.self, recipients).getElement())
                        .build();
    }

    private final class User {
        private final DummyConnection connection;
        private final EntityBareJid jid;
        private final OpenPgpManager openPgpManager;
        private final OpenPgpSelf self;

        private User(String name) throws Exception {
            connection = new DummyConnection(name, "password", "example.org");
            // Nobody answers the attempt to look up further keys.
            connection.setReplyTimeout(100);
            connection.connect().login();
            jid = connection.getUser().asEntityBareJid();

            openPgpManager = OpenPgpManager.getInstanceFor(connection);
            openPgpManager.setOpenPgpProvider(new PainlessOpenPgpProvider(
                            new FileBasedOpenPgpStore(directory.resolve(name).toFile())));
            openPgpManager.generateAndImportKeyPair(jid);
            self = openPgpManager.getOpenPgpSelf();
            announceKeyOf(self);
        }

        private void setContacts(BiFunction<BareJid, OpenPgpStore, OpenPgpContact> contactFactory) {
            File storeDirectory = directory.resolve(jid.getLocalpart().toString()).toFile();
            openPgpManager.setOpenPgpProvider(new PainlessOpenPgpProvider(new FileBasedOpenPgpStore(storeDirectory) {
                @Override
                public synchronized OpenPgpContact getOpenPgpContact(BareJid contactsJid) {
                    return contactFactory.apply(contactsJid, this);
                }
            }));
        }

        private void learnKeysOf(User user) throws Exception {
            openPgpManager.getOpenPgpProvider().getStore().importPublicKey(user.jid,
                            user.self.getAnnouncedPublicKeys().iterator().next());
            announceKeyOf(user.self);
            openPgpManager.getOpenPgpContact(user.jid).trust(user.self.getSigningKeyFingerprint());
        }

        @SuppressWarnings("JavaUtilDate")
        private void announceKeyOf(OpenPgpSelf user) throws Exception {
            openPgpManager.getOpenPgpProvider().getStore().setAnnouncedFingerprintsOf(user.getJid(),
                            Collections.singletonMap(user.getSigningKeyFingerprint(), new Date()));
        }
    }
}
