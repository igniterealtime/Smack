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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.jivesoftware.smackx.ox.OpenPgpDecryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.pgpainless.PGPainless;
import org.pgpainless.key.protection.SecretKeyRingProtector;

/**
 * Tests the messages that are sent by {@link OXInstantMessagingManager#sendOxMessage(EntityBareJid, CharSequence)}.
 */
public class SendOxMessageTest extends SmackTestSuite {

    private static final EntityBareJid BOB = JidCreate.entityBareFromOrThrowUnchecked("bob@example.org");

    @TempDir
    private Path directory;

    // The managers only have a weak reference to the connection, hence it could be garbage collected without this field.
    private DummyConnection connection;
    private OpenPgpStore store;
    private OpenPgpManager openPgpManager;
    private OXInstantMessagingManager manager;
    private EntityBareJid ownJid;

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
        openPgpManager = OpenPgpManager.getInstanceFor(connection);
        openPgpManager.setOpenPgpProvider(new PainlessOpenPgpProvider(store));
        ownJid = connection.getUser().asEntityBareJid();
        openPgpManager.generateAndImportKeyPair(ownJid);
        manager = OXInstantMessagingManager.getInstanceFor(connection);
    }

    @Test
    public void messageHasTypeChatTest() throws SmackException, InterruptedException, IOException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, OpenPgpException {
        createContact(BOB);

        manager.sendOxMessage(BOB, "Hello World!");

        assertEquals(1, sentMessages.size());
        Message message = sentMessages.get(0);
        assertEquals(Message.Type.chat, message.getType());
        assertEquals(BOB, message.getTo());
        assertNotNull(OpenPgpElement.fromStanza(message));
    }

    @Test
    public void contactWithoutTrustedKeyTest() throws IOException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        OpenPgpContact bob = createContact(BOB);
        bob.distrust(bob.getTrustedFingerprints().iterator().next());

        OpenPgpException exception = assertThrows(OpenPgpException.class, () -> manager.sendOxMessage(BOB, "Hello World!"));
        assertEquals("There is no trusted key of bob@example.org that can be used to encrypt", exception.getMessage());
        assertInstanceOf(PGPException.class, exception.getCause());
        assertEquals(0, sentMessages.size());
    }

    @Test
    public void noteToSelfWithoutAnnouncedKeyTest() throws SmackException, InterruptedException, IOException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, OpenPgpException {
        assertEquals(Collections.emptyMap(), store.getAnnouncedFingerprintsOf(ownJid));
        manager.sendOxMessage(ownJid, "Hello World!");
        assertTrue(decryptOwnMessage(store).isVerified());
    }

    /**
     * The announced key was revoked, and the new one is not announced yet.
     *
     * @throws SmackException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     * @throws OpenPgpException if the test fails.
     */
    @SuppressWarnings("JavaUtilDate")
    @Test
    public void noteToSelfWithRevokedAnnouncedKeyTest() throws SmackException, InterruptedException, IOException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, OpenPgpException {
        OpenPgpV4Fingerprint revokedKey = openPgpManager.getOurFingerprint();
        PGPSecretKeyRing key = PGPainless.modifyKeyRing(store.getSecretKeyRing(ownJid, revokedKey))
                        .revoke(SecretKeyRingProtector.unprotectedKeys()).done().getPGPSecretKeyRing();
        store.importSecretKey(ownJid, key);
        store.importPublicKey(ownJid, key.toCertificate());
        store.setAnnouncedFingerprintsOf(ownJid, Collections.singletonMap(revokedKey, new Date()));
        assertThrows(OpenPgpException.class, () -> manager.sendOxMessage(ownJid, "Hello World!"));

        OpenPgpV4Fingerprint newKey = openPgpManager.generateAndImportKeyPair(ownJid);
        assertEquals(newKey, openPgpManager.getOurFingerprint());
        manager.sendOxMessage(ownJid, "Hello World!");
        assertTrue(decryptOwnMessage(store).isVerified());
    }

    /**
     * Every client may have its own key. All of them have to be able to read a message that we send to ourselves.
     *
     * @throws SmackException if the test fails.
     * @throws InterruptedException if the test fails.
     * @throws IOException if the test fails.
     * @throws PGPException if the test fails.
     * @throws NoSuchAlgorithmException if the test fails.
     * @throws NoSuchProviderException if the test fails.
     * @throws InvalidAlgorithmParameterException if the test fails.
     * @throws MissingUserIdOnKeyException if the test fails.
     * @throws OpenPgpException if the test fails.
     */
    @Test
    public void noteToSelfIsEncryptedToOtherOwnKeysTest() throws SmackException, InterruptedException, IOException, PGPException,
                    NoSuchAlgorithmException, NoSuchProviderException, InvalidAlgorithmParameterException,
                    MissingUserIdOnKeyException, OpenPgpException {
        OpenPgpStore otherStore = new FileBasedOpenPgpStore(directory.resolve("other").toFile());
        PGPSecretKeyRing otherKey = otherStore.generateKeyRing(ownJid);
        otherStore.importSecretKey(ownJid, otherKey);
        announceAndTrust(ownJid, otherKey);

        manager.sendOxMessage(ownJid, "Hello World!");
        assertTrue(decryptOwnMessage(store).isVerified());
        // The other client does not know the key that signed the message.
        assertFalse(decryptOwnMessage(otherStore).isVerified());
    }

    private OpenPgpMessage decryptOwnMessage(OpenPgpStore store) throws OpenPgpException {
        assertEquals(1, sentMessages.size());
        return new PainlessOpenPgpProvider(store).decryptAndOrVerify(new OpenPgpDecryptionRequest(null, null,
                        OpenPgpElement.fromStanza(sentMessages.get(0)), ownJid, ownJid, null));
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
    private OpenPgpContact createContact(BareJid jid) throws IOException, PGPException, NoSuchAlgorithmException,
                    NoSuchProviderException, InvalidAlgorithmParameterException, MissingUserIdOnKeyException {
        return announceAndTrust(jid, store.generateKeyRing(jid));
    }

    @SuppressWarnings("JavaUtilDate")
    private OpenPgpContact announceAndTrust(BareJid jid, PGPSecretKeyRing key) throws IOException, PGPException,
                    MissingUserIdOnKeyException {
        OpenPgpV4Fingerprint fingerprint = OpenPgpKeyUtil.getFingerprint(key);
        store.importPublicKey(jid, key.toCertificate());
        store.setAnnouncedFingerprintsOf(jid, Collections.singletonMap(fingerprint, new Date()));
        OpenPgpContact contact = store.getOpenPgpContact(jid);
        contact.trust(fingerprint);
        return contact;
    }
}
