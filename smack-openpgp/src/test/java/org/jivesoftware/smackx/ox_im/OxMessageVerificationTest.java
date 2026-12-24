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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpSelf;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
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
                        (contact, originalMessage, signcryptElement, metadata) -> receivedByBob.add(signcryptElement));
    }

    @Test
    public void messageSignedBySenderIsAccepted() throws Exception {
        for (Jid outerTo : new Jid[] { bob.jid, bob.connection.getUser(), null }) {
            bob.connection.processStanza(messageFromAlice(alice, bob.jid, outerTo));

            SigncryptElement received = receivedByBob.poll(30, TimeUnit.SECONDS);
            assertEquals(BODY, received.<Message.Body>getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE).getMessage());
        }
    }

    @Test
    public void messageSignedBySomeoneElseIsIgnored() throws Exception {
        assertIsIgnored(messageFromAlice(mallory, bob.jid, bob.jid));
    }

    /**
     * Alice sent the message to Carol, who forwards it to Bob.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void messageForSomeoneElseIsIgnored() throws Exception {
        assertIsIgnored(messageFromAlice(alice, JidCreate.entityBareFrom("carol@example.org"), bob.jid));
    }

    private void assertIsIgnored(Message message) throws Exception {
        try (LogRecordCounter warnings = LogRecordCounter.attachTo(OpenPgpManager.class, Level.WARNING)) {
            bob.connection.processStanza(message);

            // The message is processed asynchronously, and the listeners would be invoked instead of logging a warning.
            while (warnings.getCount() == 0) {
                assertNull(receivedByBob.poll(20, TimeUnit.MILLISECONDS));
            }
        }
        assertTrue(receivedByBob.isEmpty());
    }

    private Message messageFromAlice(User signer, Jid signedTo, Jid outerTo) throws Exception {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, BODY));
        SigncryptElement signcryptElement = new SigncryptElement(Collections.singleton(signedTo), payload);
        Set<OpenPgpContact> recipients = Collections.singleton(signer.openPgpManager.getOpenPgpContact(bob.jid));

        return StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .from(alice.connection.getUser())
                        .to(outerTo)
                        .setBody("This message is encrypted")
                        .addExtension(signer.openPgpManager.getOpenPgpProvider().signAndEncrypt(signcryptElement,
                                        signer.self, recipients).getElement())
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
