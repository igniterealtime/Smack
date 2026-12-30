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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.MessageBuilder;
import org.jivesoftware.smack.packet.StanzaBuilder;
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

    private static final String ELEMENT_CONTENT = "AAAA";

    private static final OpenPgpSignatureInfo SIGNATURE = new OpenPgpSignatureInfo(
                    "0123456789ABCDEF0123456789ABCDEF01234567", null, Instant.ofEpochSecond(1767225600));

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

    private static OpenPgpMessage verified(OpenPgpMessage.State state, String content) {
        return new OpenPgpMessage(content.getBytes(StandardCharsets.UTF_8), state, Collections.singletonList(SIGNATURE));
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
