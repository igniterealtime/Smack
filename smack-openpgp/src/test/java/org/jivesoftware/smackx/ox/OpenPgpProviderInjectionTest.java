/*
 *
 * Copyright 2026 Florian Schmaus.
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
package org.jivesoftware.smackx.ox;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.MessageBuilder;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.eme.element.ExplicitMessageEncryptionElement;
import org.jivesoftware.smackx.eme.element.ExplicitMessageEncryptionElement.ExplicitMessageEncryptionProtocol;
import org.jivesoftware.smackx.hints.element.StoreHint;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener.Reason;
import org.jivesoftware.smackx.ox.listener.SigncryptElementReceivedListener;
import org.jivesoftware.smackx.ox.provider.SignElementProvider;
import org.jivesoftware.smackx.ox_im.OXInstantMessagingManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests an {@link OpenPgpProvider} of the application, which does not have a store. Hence this class must neither use types of
 * PGPainless nor of Bouncy Castle.
 */
@Timeout(120)
public class OpenPgpProviderInjectionTest extends SmackTestSuite {

    private static final EntityBareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.org");
    private static final EntityBareJid BOB = JidCreate.entityBareFromOrThrowUnchecked("bob@example.org");
    private static final EntityBareJid CAROL = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");

    private static final String ELEMENT_CONTENT = "AAAA";

    private static final OpenPgpSignatureInfo SIGNATURE = new OpenPgpSignatureInfo(
                    OpenPgpV4Fingerprint.from("0123456789ABCDEF0123456789ABCDEF01234567"), null,
                    Instant.ofEpochSecond(1767225600));

    private DummyConnection connection;
    private OpenPgpManager manager;
    private TestProvider provider;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        connection = new DummyConnection("bob", "password", "example.org");
        connection.connect();
        connection.login();
        provider = new TestProvider();
        manager = OpenPgpManager.getInstanceFor(connection);
        manager.setOpenPgpProvider(provider);
    }

    @Test
    public void verifiedMessageIsReceivedTest() throws InterruptedException {
        OpenPgpMessage message = verified(OpenPgpMessage.State.signcrypt, signcrypt(BOB, "Hello World!"));
        provider.decryption = request -> message;
        BlockingQueue<Object> received = new LinkedBlockingQueue<>();
        manager.registerSigncryptReceivedListener((sender, originalMessage, signcryptElement, openPgpMessage) ->
                        received.addAll(Arrays.asList(sender, originalMessage, signcryptElement, openPgpMessage)));

        Message stanza = messageFromAlice(BOB);
        connection.processStanza(stanza);

        assertEquals(ALICE, received.poll(30, TimeUnit.SECONDS));
        assertSame(stanza, received.poll(30, TimeUnit.SECONDS));
        assertEquals("Hello World!", getBody((OpenPgpContentElement) received.poll(30, TimeUnit.SECONDS)));
        assertSame(message, received.poll(30, TimeUnit.SECONDS));

        OpenPgpDecryptionRequest request = provider.requests.poll();
        assertSame(connection, request.getConnection());
        assertSame(stanza, request.getMessage());
        assertEquals(ELEMENT_CONTENT, request.getElement().getEncryptedBase64MessageContent());
        assertEquals(ALICE, request.getSender());
        assertEquals(BOB, request.getOwnJid());
    }

    @Test
    public void messageIsDecryptedManuallyTest() throws SmackException, OpenPgpException, XmlPullParserException,
                    IOException {
        OXInstantMessagingManager oxManager = OXInstantMessagingManager.getInstanceFor(connection);
        OpenPgpElement element = new OpenPgpElement(ELEMENT_CONTENT);

        OpenPgpMessage message = verified(OpenPgpMessage.State.signcrypt, signcrypt(BOB, "Hello World!"));
        provider.decryption = request -> message;
        assertSame(message, manager.decryptOpenPgpElement(element, ALICE));
        assertSame(message, oxManager.decryptAndVerify(element, ALICE));

        OpenPgpMessage signedMessage = verified(OpenPgpMessage.State.sign, signcrypt(BOB, "Hello World!"));
        provider.decryption = request -> signedMessage;
        assertSame(signedMessage, manager.decryptOpenPgpElement(element, ALICE));
        assertThrows(OpenPgpException.class, () -> oxManager.decryptAndVerify(element, ALICE));

        provider.decryption = request -> null;
        assertThrows(OpenPgpException.class, () -> manager.decryptOpenPgpElement(element, ALICE));

        manager.setOpenPgpProvider(null);
        assertThrows(IllegalStateException.class, () -> manager.decryptOpenPgpElement(element, ALICE));
    }

    @Test
    public void contentIsPassedToProviderTest() throws SmackException, OpenPgpException, XmlPullParserException, IOException {
        MessageBuilder messageBuilder = StanzaBuilder.buildMessage();
        Set<EntityBareJid> recipients = Collections.singleton(ALICE);
        OXInstantMessagingManager.getInstanceFor(connection).addOxMessage(messageBuilder, recipients,
                        Collections.singletonList(new Message.Body(null, "Hello World!")));

        assertEquals(BOB, provider.ownJid);
        assertEquals(recipients, new HashSet<>(provider.recipients));
        OpenPgpContentElement content = new OpenPgpMessage(provider.signcryptContent, OpenPgpMessage.State.signcrypt,
                        Collections.emptyList()).getOpenPgpContentElement();
        assertEquals(new HashSet<Jid>(Arrays.asList(ALICE, BOB)), new HashSet<Jid>(content.getTo()));
        assertEquals("Hello World!", getBody(content));

        Message message = messageBuilder.build();
        assertEquals(ELEMENT_CONTENT, OpenPgpElement.fromStanza(message).getEncryptedBase64MessageContent());
        assertTrue(ExplicitMessageEncryptionElement.hasProtocol(message, ExplicitMessageEncryptionProtocol.openpgpV0));
        assertTrue(StoreHint.hasHint(message));
        assertNotNull(message.getBody());
        assertFalse(message.getBody().contains("Hello World!"));
    }

    @Test
    public void contentIsSentUnchangedTest() throws SmackException, OpenPgpException {
        OXInstantMessagingManager oxManager = OXInstantMessagingManager.getInstanceFor(connection);
        List<Message.Body> payload = Collections.singletonList(new Message.Body(null, "\u00e4\ud83d\ude00"));
        oxManager.signAndEncrypt(Collections.singleton(ALICE), payload);
        String content = new String(provider.signcryptContent, StandardCharsets.UTF_8);
        assertTrue(content.contains("\u00e4\ud83d\ude00"), content);
        assertArrayEquals(content.getBytes(StandardCharsets.UTF_8), provider.signcryptContent);
    }

    @Test
    public void messageCanNotBeCreatedTest() {
        OXInstantMessagingManager oxManager = OXInstantMessagingManager.getInstanceFor(connection);

        provider.encrypted = null;
        assertThrows(OpenPgpException.class, () -> oxManager.sendOxMessage(ALICE, "Hello World!"));

        manager.setOpenPgpProvider(null);
        assertThrows(IllegalStateException.class, () -> oxManager.sendOxMessage(ALICE, "Hello World!"));
    }

    @Test
    public void decryptionFailedTest() throws InterruptedException {
        OpenPgpException exception = new OpenPgpException("Thrown by the test");
        provider.decryption = request -> {
            throw exception;
        };
        Failure failure = receiveIgnoredMessage(BOB, Reason.DECRYPTION_FAILED);
        assertNull(failure.openPgpMessage);
        assertSame(exception, failure.cause);
    }

    @Test
    public void defectiveProviderTest() throws InterruptedException {
        IllegalStateException exception = new IllegalStateException("Thrown by the test");
        provider.decryption = request -> {
            throw exception;
        };
        Failure failure = receiveIgnoredMessage(BOB, Reason.PROVIDER_ERROR);
        assertNull(failure.openPgpMessage);
        assertSame(exception, failure.cause);

        provider.decryption = request -> null;
        failure = receiveIgnoredMessage(BOB, Reason.PROVIDER_ERROR);
        assertNull(failure.openPgpMessage);
        assertNull(failure.cause);

        // The next message is still processed.
        assertIsReceived(BOB, verified(OpenPgpMessage.State.signcrypt, signcrypt(BOB, "Hello World!")));
    }

    /**
     * The content would be invalid, but it must not be parsed as it may be the one of someone else.
     *
     * @throws InterruptedException if the thread is interrupted.
     */
    @Test
    public void notSignedBySenderTest() throws InterruptedException {
        for (OpenPgpMessage.State state : Arrays.asList(OpenPgpMessage.State.signcrypt, OpenPgpMessage.State.sign)) {
            OpenPgpMessage message = new OpenPgpMessage(bytes("Not XML"), state, Collections.emptyList());
            assertIsIgnored(BOB, message, Reason.NOT_SIGNED_BY_SENDER, false);
        }
    }

    @Test
    public void invalidContentTest() throws InterruptedException {
        for (String content : Arrays.asList("Not XML", "", "<signcrypt xmlns='urn:xmpp:openpgp:0'>", "<foo xmlns='bar'/>")) {
            assertIsIgnored(BOB, verified(OpenPgpMessage.State.signcrypt, content), Reason.INVALID_CONTENT, true);
        }
    }

    @Test
    public void contentDoesNotMatchStateTest() throws InterruptedException {
        try (LogRecordCounter counter = LogRecordCounter.attachTo(SignElementProvider.class, Level.INFO)) {
            assertIsIgnored(BOB, verified(OpenPgpMessage.State.signcrypt, sign("")), Reason.CONTENT_DOES_NOT_MATCH_STATE, true);
            // The message claims to be signed, but it is not.
            OpenPgpMessage message = new OpenPgpMessage(bytes(sign("<rpad>abc</rpad>")), OpenPgpMessage.State.crypt,
                            Collections.emptyList());
            assertIsIgnored(BOB, message, Reason.CONTENT_DOES_NOT_MATCH_STATE, true);
            assertEquals(0, counter.getCount());
        }
    }

    @Test
    public void notAddressedToUsTest() throws InterruptedException {
        OpenPgpMessage messageForCarol = verified(OpenPgpMessage.State.signcrypt, signcrypt(CAROL, "Hello World!"));
        assertIsIgnored(BOB, messageForCarol, Reason.NOT_ADDRESSED_TO_US, false);
        assertIsIgnored(null, messageForCarol, Reason.NOT_ADDRESSED_TO_US, false);
        // The recipient of the stanza is not protected.
        assertIsIgnored(CAROL, messageForCarol, Reason.NOT_ADDRESSED_TO_US, false);

        OpenPgpMessage message = verified(OpenPgpMessage.State.signcrypt, signcrypt(BOB, "Hello World!"));
        assertIsReceived(null, message);
        assertIsReceived(connection.getUser(), message);
        assertIsIgnored(CAROL, message, Reason.NOT_ADDRESSED_TO_US, false);

        OpenPgpMessage messageForBoth = verified(OpenPgpMessage.State.signcrypt,
                        signcrypt(BOB, "Hello World!").replace("<time ", "<to jid='" + CAROL + "'/><time "));
        assertIsReceived(BOB, messageForBoth);
        assertIsReceived(CAROL, messageForBoth);
    }

    @Test
    public void noListenerTest() throws InterruptedException {
        OpenPgpMessage signcrypted = verified(OpenPgpMessage.State.signcrypt, signcrypt(BOB, "Hello World!"));
        OpenPgpMessage signed = verified(OpenPgpMessage.State.sign, sign(""));
        OpenPgpMessage encrypted = new OpenPgpMessage(bytes("<crypt xmlns='urn:xmpp:openpgp:0'><to jid='" + BOB
                        + "'/><time stamp='2026-01-01T00:00:00Z'/><rpad>abc</rpad><payload/></crypt>"), OpenPgpMessage.State.crypt, Collections.emptyList());
        List<OpenPgpMessage> messages = Arrays.asList(signcrypted, signed, encrypted);
        for (OpenPgpMessage message : messages) {
            assertIsIgnored(BOB, message, Reason.NO_LISTENER, false);
        }

        // The listeners were notified, even if they throw an exception.
        BlockingQueue<OpenPgpMessage> received = new LinkedBlockingQueue<>();
        manager.registerSigncryptReceivedListener((sender, originalMessage, element, message) -> {
            received.add(message);
            throw new IllegalStateException("Thrown by the test");
        });
        manager.registerSignElementReceivedListener((sender, originalMessage, element, message) -> {
            received.add(message);
            throw new IllegalStateException("Thrown by the test");
        });
        manager.registerCryptElementReceivedListener((sender, originalMessage, element, message) -> {
            received.add(message);
            throw new IllegalStateException("Thrown by the test");
        });
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        manager.addOpenPgpMessageFailedListener(failureListener(failures));
        for (OpenPgpMessage message : messages) {
            provider.decryption = request -> message;
            connection.processStanza(messageFromAlice(BOB));
            assertSame(message, received.poll(30, TimeUnit.SECONDS));
        }
        provider.decryption = request -> null;
        connection.processStanza(messageFromAlice(BOB));
        assertEquals(Reason.PROVIDER_ERROR, failures.poll(30, TimeUnit.SECONDS).reason);
        assertTrue(failures.isEmpty());
    }

    @Test
    public void noProviderTest() throws InterruptedException {
        manager.setOpenPgpProvider(null);
        Failure failure = receiveIgnoredMessage(BOB, Reason.NO_PROVIDER);
        assertNull(failure.openPgpMessage);
        assertNull(failure.cause);
    }

    @Test
    public void ownJidUnknownTest() throws InterruptedException {
        connection.disconnect();
        assertNull(connection.getUser());
        Failure failure = receiveIgnoredMessage(BOB, Reason.OWN_JID_UNKNOWN);
        assertNull(failure.openPgpMessage);
        assertNull(failure.cause);
        assertTrue(provider.requests.isEmpty());
    }

    /**
     * The new provider may have other keys.
     *
     * @throws InterruptedException if the thread is interrupted.
     */
    @Test
    public void waitingMessagesAreProcessedByPreviousProviderTest() throws InterruptedException {
        CountDownLatch providerReplaced = new CountDownLatch(1);
        provider.decryption = request -> {
            try {
                providerReplaced.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            return null;
        };
        TestProvider newProvider = new TestProvider();
        newProvider.decryption = request -> null;
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        manager.addOpenPgpMessageFailedListener(failureListener(failures));

        // This listener is invoked after the one of OpenPgpManager.
        CountDownLatch areWaiting = new CountDownLatch(2);
        connection.addSyncStanzaListener(stanza -> areWaiting.countDown(), StanzaTypeFilter.MESSAGE);
        connection.processStanza(messageFromAlice(BOB));
        connection.processStanza(messageFromAlice(BOB));
        assertTrue(areWaiting.await(30, TimeUnit.SECONDS));
        manager.setOpenPgpProvider(newProvider);
        connection.processStanza(messageFromAlice(BOB));
        providerReplaced.countDown();

        for (int i = 0; i < 3; i++) {
            assertNotNull(failures.poll(30, TimeUnit.SECONDS));
        }
        assertEquals(2, provider.requests.size());
        assertEquals(1, newProvider.requests.size());
    }

    @Test
    public void throwingFailureListenerTest() throws InterruptedException {
        provider.decryption = request -> null;
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        for (int i = 0; i < 2; i++) {
            OpenPgpMessageFailedListener listener = failureListener(failures);
            manager.addOpenPgpMessageFailedListener((sender, message, reason, openPgpMessage, cause) -> {
                listener.openPgpMessageFailed(sender, message, reason, openPgpMessage, cause);
                throw new IllegalStateException("Thrown by the test");
            });
        }
        for (int i = 0; i < 2; i++) {
            connection.processStanza(messageFromAlice(BOB));
            for (int j = 0; j < 2; j++) {
                assertNotNull(failures.poll(30, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    public void addAndRemoveFailureListenerTest() throws InterruptedException {
        provider.decryption = request -> null;
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        OpenPgpMessageFailedListener listener = failureListener(failures);
        assertFalse(manager.removeOpenPgpMessageFailedListener(listener));
        assertTrue(manager.addOpenPgpMessageFailedListener(listener));
        assertFalse(manager.addOpenPgpMessageFailedListener(listener));
        assertTrue(manager.removeOpenPgpMessageFailedListener(listener));

        receiveIgnoredMessage(BOB, Reason.PROVIDER_ERROR);
        receiveIgnoredMessage(BOB, Reason.PROVIDER_ERROR);
        // The first message was completely processed before the second one.
        assertTrue(failures.isEmpty());
    }

    @Test
    public void otherMessagesAreNotReportedTest() throws InterruptedException {
        provider.decryption = request -> null;
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        manager.addOpenPgpMessageFailedListener(failureListener(failures));

        Message message = messageFromAlice(BOB);
        for (Message.Type type : Arrays.asList(Message.Type.error, Message.Type.groupchat, Message.Type.headline)) {
            connection.processStanza(message.asBuilder().ofType(type).build());
        }
        connection.processStanza(message.asBuilder().from((Jid) null).build());
        connection.processStanza(message.asBuilder().from(ALICE.asDomainBareJid()).build());
        connection.processStanza(message);

        assertSame(message, failures.poll(30, TimeUnit.SECONDS).message);
        assertTrue(failures.isEmpty());
        assertEquals(1, provider.requests.size());
    }

    /**
     * Without a listener nobody would notice that a message is ignored.
     *
     * @throws InterruptedException if the thread is interrupted.
     */
    @Test
    public void ignoredMessageIsLoggedWithoutFailureListenerTest() throws InterruptedException {
        IllegalStateException exception = new IllegalStateException("Thrown by the test");
        provider.decryption = request -> {
            throw exception;
        };
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.FINE)) {
            connection.processStanza(messageFromAlice(BOB));
            long start = System.nanoTime();
            while (counter.getCount() < 2 && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30)) {
                Thread.sleep(10);
            }
            List<LogRecord> records = counter.getRecords();
            assertEquals(2, records.size());
            assertEquals(Level.FINE, records.get(0).getLevel());
            assertSame(exception, records.get(0).getThrown());
            assertEquals(Level.WARNING, records.get(1).getLevel());
            assertNull(records.get(1).getThrown());
            assertEquals("Ignoring OpenPGP message from alice@example.org: PROVIDER_ERROR", records.get(1).getMessage());
        }
    }

    private void assertIsReceived(Jid outerTo, OpenPgpMessage message) throws InterruptedException {
        provider.decryption = request -> message;
        BlockingQueue<OpenPgpMessage> received = new LinkedBlockingQueue<>();
        SigncryptElementReceivedListener listener = (sender, originalMessage, element, openPgpMessage) ->
                        received.add(openPgpMessage);
        manager.registerSigncryptReceivedListener(listener);
        try {
            connection.processStanza(messageFromAlice(outerTo));
            assertSame(message, received.poll(30, TimeUnit.SECONDS));
        } finally {
            manager.unregisterSigncryptElementReceivedListener(listener);
        }
    }

    private void assertIsIgnored(Jid outerTo, OpenPgpMessage message, Reason reason, boolean hasCause)
                    throws InterruptedException {
        provider.decryption = request -> message;
        Failure failure = receiveIgnoredMessage(outerTo, reason);
        assertSame(message, failure.openPgpMessage);
        assertEquals(hasCause, failure.cause != null);
    }

    /**
     * Receive a message which is not accepted. It must not be logged, as there is a listener.
     *
     * @param outerTo the recipient of the stanza.
     * @param reason the expected reason.
     * @return what was passed to the listener.
     * @throws InterruptedException if the thread is interrupted.
     */
    private Failure receiveIgnoredMessage(Jid outerTo, Reason reason) throws InterruptedException {
        BlockingQueue<Failure> failures = new LinkedBlockingQueue<>();
        OpenPgpMessageFailedListener listener = failureListener(failures);
        manager.addOpenPgpMessageFailedListener(listener);
        Message message = messageFromAlice(outerTo);
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpManager.class, Level.ALL)) {
            connection.processStanza(message);
            Failure failure = failures.poll(30, TimeUnit.SECONDS);
            assertNotNull(failure);
            assertEquals(ALICE, failure.sender);
            assertSame(message, failure.message);
            assertEquals(reason, failure.reason);

            // Once this message is reported, the previous one is completely processed.
            Message nextMessage = messageFromAlice(outerTo);
            connection.processStanza(nextMessage);
            assertSame(nextMessage, failures.poll(30, TimeUnit.SECONDS).message);
            assertEquals(0, counter.getCount());
            return failure;
        } finally {
            manager.removeOpenPgpMessageFailedListener(listener);
        }
    }

    private static OpenPgpMessageFailedListener failureListener(Collection<Failure> failures) {
        return (sender, message, reason, openPgpMessage, cause) ->
                        failures.add(new Failure(sender, message, reason, openPgpMessage, cause));
    }

    private static final class Failure {
        private final EntityBareJid sender;
        private final Message message;
        private final Reason reason;
        private final OpenPgpMessage openPgpMessage;
        private final Exception cause;

        private Failure(EntityBareJid sender, Message message, Reason reason, OpenPgpMessage openPgpMessage, Exception cause) {
            this.sender = sender;
            this.message = message;
            this.reason = reason;
            this.openPgpMessage = openPgpMessage;
            this.cause = cause;
        }
    }

    private static byte[] bytes(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static String sign(String padding) {
        return "<sign xmlns='urn:xmpp:openpgp:0'><to jid='" + BOB + "'/><time stamp='2026-01-01T00:00:00Z'/>" + padding
                        + "<payload/></sign>";
    }

    private static OpenPgpMessage verified(OpenPgpMessage.State state, String content) {
        return new OpenPgpMessage(bytes(content), state, Collections.singletonList(SIGNATURE));
    }

    private static String signcrypt(Jid to, String body) {
        return "<signcrypt xmlns='urn:xmpp:openpgp:0'><to jid='" + to + "'/><time stamp='2026-01-01T00:00:00Z'/>"
                        + "<rpad>abc</rpad><payload><body xmlns='jabber:client'>" + body + "</body></payload></signcrypt>";
    }

    private static String getBody(OpenPgpContentElement contentElement) {
        assertTrue(contentElement instanceof SigncryptElement);
        return contentElement.<Message.Body>getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE).getMessage();
    }

    private static Message messageFromAlice(Jid to) {
        return StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .from(JidCreate.fullFromOrThrowUnchecked(ALICE + "/resource"))
                        .to(to)
                        .addExtension(new OpenPgpElement(ELEMENT_CONTENT))
                        .build();
    }

    private interface Decryption {
        OpenPgpMessage decrypt(OpenPgpDecryptionRequest request) throws OpenPgpException;
    }

    /**
     * A provider that asks someone else to process the messages, in this case the test.
     */
    private static final class TestProvider implements OpenPgpProvider {
        private final BlockingQueue<OpenPgpDecryptionRequest> requests = new LinkedBlockingQueue<>();

        private volatile Decryption decryption;

        private OpenPgpElement encrypted = new OpenPgpElement(ELEMENT_CONTENT);
        private byte[] signcryptContent;
        private BareJid ownJid;
        private List<BareJid> recipients;

        @Override
        public OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException {
            requests.add(request);
            return decryption.decrypt(request);
        }

        @Override
        public OpenPgpElement signAndEncrypt(byte[] signcryptContent, BareJid ownJid,
                        Collection<? extends BareJid> recipients) {
            this.signcryptContent = signcryptContent;
            this.ownJid = ownJid;
            this.recipients = new ArrayList<>(recipients);
            return encrypted;
        }
    }
}
