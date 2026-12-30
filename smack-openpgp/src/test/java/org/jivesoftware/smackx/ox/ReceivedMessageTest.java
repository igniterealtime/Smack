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
package org.jivesoftware.smackx.ox;

import static org.jivesoftware.smackx.ox.OpenPgpPackets.compress;
import static org.jivesoftware.smackx.ox.OpenPgpPackets.concat;
import static org.jivesoftware.smackx.ox.OpenPgpPackets.encrypt;
import static org.jivesoftware.smackx.ox.OpenPgpPackets.literalData;
import static org.jivesoftware.smackx.ox.OpenPgpPackets.onePassSignature;
import static org.jivesoftware.smackx.ox.OpenPgpPackets.signature;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.pgpainless.exception.MessageNotIntegrityProtectedException;
import org.pgpainless.exception.MissingDecryptionMethodException;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Tests which OpenPGP messages are accepted, and which of their signatures are considered to be valid. Bob is the recipient
 * of all messages, and knows the keys of Alice and Mallory.
 */
@SuppressWarnings("JavaUtilDate")
public class ReceivedMessageTest extends SmackTestSuite {

    private static final long DAY = 24 * 60 * 60 * 1000;

    private static final BareJid ALICE = JidCreate.entityBareFromOrThrowUnchecked("alice@example.org");
    private static final BareJid BOB = JidCreate.entityBareFromOrThrowUnchecked("bob@example.org");
    private static final BareJid MALLORY = JidCreate.entityBareFromOrThrowUnchecked("mallory@example.org");

    private final Date now = new Date();

    @TempDir
    private Path directory;

    private DummyConnection connection;
    private OpenPgpStore store;
    private PGPSecretKeyRing alice;
    private PGPSecretKeyRing bob;
    private PGPSecretKeyRing mallory;

    @BeforeEach
    public void setUp() throws InterruptedException, IOException, MissingUserIdOnKeyException, PGPException,
            SmackException, XMPPException {
        connection = new DummyConnection();
        // Nobody answers the attempt to look up further keys.
        connection.setReplyTimeout(100);
        connection.connect().login();
        TopLevelStreamElement sentPacket;
        do {
            sentPacket = connection.getSentPacket(0);
        } while (sentPacket != null);

        store = new FileBasedOpenPgpStore(directory.toFile());
        Date creation = new Date(now.getTime() - 100 * DAY);
        alice = OpenPgpPackets.generateKey(ALICE, creation, 0);
        bob = OpenPgpPackets.generateKey(BOB, creation, 0);
        mallory = OpenPgpPackets.generateKey(MALLORY, creation, 0);
        store.importSecretKey(BOB, bob);
        learnKey(BOB, bob);
        learnKey(ALICE, alice);
        learnKey(MALLORY, mallory);
    }

    @Test
    public void signatureInsideOfEncryptionTest() throws IOException, PGPException, XmlPullParserException {
        byte[] content = signcrypt();
        byte[] signed = concat(signature(alice, content, now), literalData(content));
        byte[] onePassSigned = concat(onePassSignature(alice, false), literalData(content),
                signature(alice, content, now));

        for (byte[] packets : Arrays.asList(signed, onePassSigned, compress(signed), compress(onePassSigned))) {
            OpenPgpMessage message = decrypt(encryptToBob(packets), ALICE);
            assertEquals(OpenPgpMessage.State.signcrypt, message.getState());
            assertTrue(message.getMetadata().isVerified());
        }
    }

    /**
     * Mallory guesses what Alice has written, and has got the encrypted message.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void signatureOutsideOfEncryptionTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(alice, content, now), literalData(content)));
        byte[] unsignedMessage = encryptToBob(literalData(content));
        byte[] signature = signature(mallory, content, now);
        byte[] wrongSignature = signature(mallory, new byte[] { 'x' }, now);

        assertNotAcceptedFromMallory(concat(signature, message));
        assertNotAcceptedFromMallory(concat(wrongSignature, message));
        assertNotAcceptedFromMallory(concat(wrongSignature, wrongSignature, signature, message));
        assertNotAcceptedFromMallory(concat(onePassSignature(mallory, true), message, signature));
        assertNotAcceptedFromMallory(compress(concat(signature, message)));
        assertNotAcceptedFromMallory(concat(signature, unsignedMessage));

        assertFalse(decrypt(message, MALLORY).getMetadata().isVerified());
    }

    /**
     * Mallory is able to encrypt the message together with her signature once more.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void messageEncryptedTwiceTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(alice, content, now), literalData(content)));
        byte[] signature = signature(mallory, content, now);
        byte[] wrongSignature = signature(mallory, new byte[] { 'x' }, now);

        for (byte[] packets : Arrays.asList(message, concat(signature, message), concat(wrongSignature, message),
                compress(concat(signature, message)),
                concat(onePassSignature(mallory, true), message, signature))) {
            byte[] encryptedTwice = encryptToBob(packets);
            PGPException exception = assertThrows(PGPException.class, () -> decrypt(encryptedTwice, MALLORY));
            assertEquals("The message is encrypted more than once", exception.getMessage());
        }
    }

    private void assertNotAcceptedFromMallory(byte[] message) {
        PGPException exception = assertThrows(PGPException.class, () -> decrypt(message, MALLORY));
        assertEquals("The message has a signature outside of the encryption", exception.getMessage());
    }

    /**
     * XEP-0373 § 3.1 only allows binary messages.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created.
     */
    @Test
    public void textMessageTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] armored = OpenPgpPackets.armor(encryptToBob(concat(signature(alice, content, now), literalData(content))));
        byte[] cleartextSigned = OpenPgpPackets.signCleartext(alice, bytes(new SignElement(Collections.singleton(BOB), now,
                payload())));
        byte[] whitespace = { ' ', '\n' };

        List<byte[]> messages = Arrays.asList(armored, concat(whitespace, armored), cleartextSigned, content);
        for (byte[] message : messages) {
            assertThrows(PGPException.class, () -> decrypt(message, ALICE));
        }

        // Do not even look up the keys of the sender.
        store.deletePublicKeyRing(ALICE, new OpenPgpV4Fingerprint(alice.toCertificate()));
        for (byte[] message : messages) {
            assertThrows(PGPException.class, () -> decrypt(message, ALICE));
            assertNull(connection.getSentPacket(0));
        }
    }

    @Test
    public void modifiedMessageTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(alice, content, now), literalData(content)));
        assertTrue(decrypt(message, ALICE).getMetadata().isVerified());

        // The checksum at the end, and somewhere in the content.
        for (int position : new int[] { 1, 100 }) {
            byte[] modified = message.clone();
            modified[modified.length - position] ^= 1;
            assertThrows(IOException.class, () -> decrypt(modified, ALICE));
        }
    }

    @Test
    public void messageWithoutIntegrityProtectionTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encrypt(concat(signature(alice, content, now), literalData(content)), bob.toCertificate(), false);
        assertThrows(MessageNotIntegrityProtectedException.class, () -> decrypt(message, ALICE));
    }

    @Test
    public void messageForSomeoneElseTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encrypt(concat(signature(alice, content, now), literalData(content)), mallory.toCertificate());
        assertThrows(MissingDecryptionMethodException.class, () -> decrypt(message, ALICE));
    }

    /**
     * The clock of the sender may be ahead.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void creationTimeOfSignatureTest() throws IOException, PGPException {
        assertTrue(isVerified(ALICE, alice, now));
        assertTrue(isVerified(ALICE, alice, new Date(now.getTime() - 50 * DAY)));
        assertTrue(isVerified(ALICE, alice, new Date(now.getTime() + 60 * 1000)));
        assertFalse(isVerified(ALICE, alice, new Date(now.getTime() + DAY)));
    }

    /**
     * The clock of the sender may also have been ahead when the key was created.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void creationTimeOfKeyTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        Date creation = new Date(now.getTime() + 60 * 1000);
        PGPSecretKeyRing key = OpenPgpPackets.generateKey(carol, creation, 0);
        learnKey(carol, key);
        assertTrue(isVerified(carol, key, creation));
        assertTrue(isVerified(carol, key, new Date(creation.getTime() + 1000)));

        PGPSecretKeyRing keyOfTomorrow = OpenPgpPackets.generateKey(carol, new Date(now.getTime() + DAY), 0);
        assertThrows(MissingUserIdOnKeyException.class, () -> learnKey(carol, keyOfTomorrow));

        // Do not use such a key on our own, as it is not valid yet.
        assertTrue(OpenPgpKeyUtil.getUsableSigningKeys(key).isEmpty());
    }

    private boolean isVerified(BareJid sender, PGPSecretKeyRing signer, Date creation) throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(signer, content, creation), literalData(content)));
        return decrypt(message, sender).getMetadata().isVerified();
    }

    private void learnKey(BareJid owner, PGPSecretKeyRing key)
            throws IOException, MissingUserIdOnKeyException, PGPException {
        store.importPublicKey(owner, key.toCertificate());
        store.setAnnouncedFingerprintsOf(owner, Collections.singletonMap(new OpenPgpV4Fingerprint(key), now));
    }

    private byte[] encryptToBob(byte[] packets) throws IOException, PGPException {
        return encrypt(packets, bob.toCertificate());
    }

    private static List<ExtensionElement> payload() {
        return Collections.singletonList(new Message.Body(null, "Hello World!"));
    }

    private static byte[] signcrypt() {
        return bytes(new SigncryptElement(Collections.singleton(BOB), payload()));
    }

    private static byte[] bytes(OpenPgpContentElement element) {
        return element.toXML().toString().getBytes(StandardCharsets.UTF_8);
    }

    private OpenPgpMessage decrypt(byte[] message, BareJid sender) throws IOException, PGPException {
        return new PainlessOpenPgpProvider(store).decryptAndOrVerify(connection,
                new OpenPgpElement(Base64.encodeToString(message)),
                new OpenPgpSelf(BOB, store), store.getOpenPgpContact(sender));
    }
}
