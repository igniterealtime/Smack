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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Tests the messages that are sent by {@link OXInstantMessagingManager#sendOxMessage(OpenPgpContact, CharSequence)}.
 */
public class SendOxMessageTest extends SmackTestSuite {

    @TempDir
    private Path directory;

    // The managers only have a weak reference to the connection, hence it could be garbage collected without this field.
    private DummyConnection connection;
    private OpenPgpStore store;
    private OXInstantMessagingManager manager;

    private final List<Message> sentMessages = new ArrayList<>();

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException {
        connection = new DummyConnection() {
            @Override
            protected void sendInternal(TopLevelStreamElement element) {
                if (element instanceof Message) {
                    sentMessages.add((Message) element);
                }
            }
        };
        connection.connect();
        connection.login();
        store = new FileBasedOpenPgpStore(directory.toFile());
        OpenPgpManager openPgpManager = OpenPgpManager.getInstanceFor(connection);
        openPgpManager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        openPgpManager.generateAndImportKeyPair(openPgpManager.getJidOrThrow());
        manager = OXInstantMessagingManager.getInstanceFor(connection);
    }

    @Test
    public void messageHasTypeChatTest() throws SmackException, InterruptedException, IOException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException {
        OpenPgpContact bob = createContact(JidCreate.bareFromOrThrowUnchecked("bob@example.org"));

        manager.sendOxMessage(bob, "Hello World!");

        assertEquals(1, sentMessages.size());
        Message message = sentMessages.get(0);
        assertEquals(Message.Type.chat, message.getType());
        assertEquals(bob.getJid(), message.getTo());
        assertNotNull(OpenPgpElement.fromStanza(message));
    }

    @Test
    public void contactWithoutLocalpartTest() throws SmackException, IOException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        OpenPgpContact component = createContact(JidCreate.bareFromOrThrowUnchecked("bot.example.org"));

        assertThrows(IllegalArgumentException.class, () -> manager.sendOxMessage(component, "Hello World!"));
        assertEquals(0, sentMessages.size());
    }

    /**
     * Create a contact with a trusted key.
     *
     * @param jid the JID of the contact.
     * @return the contact.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     */
    @SuppressWarnings("JavaUtilDate")
    private OpenPgpContact createContact(BareJid jid) throws IOException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        PGPSecretKeyRing key = store.generateKeyRing(jid);
        OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(key);
        store.importPublicKey(jid, key.toCertificate());
        store.setAnnouncedFingerprintsOf(jid, Collections.singletonMap(fingerprint, new Date()));
        OpenPgpContact contact = store.getOpenPgpContact(jid);
        contact.trust(fingerprint);
        return contact;
    }
}
