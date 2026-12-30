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
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.bcpg.sig.KeyFlags;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.impl.JidCreate;
import org.pgpainless.PGPainless;
import org.pgpainless.exception.MessageNotIntegrityProtectedException;
import org.pgpainless.exception.MissingDecryptionMethodException;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.protection.SecretKeyRingProtector;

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
            PainlessOpenPgpMessage message = decrypt(encryptToBob(packets), ALICE);
            assertEquals(OpenPgpMessage.State.signcrypt, message.getState());
            assertTrue(message.getMetadata().isVerifiedSigned());

            assertArrayEquals(content, message.getContentBytes());
            assertEquals(1, message.getVerifiedSignatures().size());
            OpenPgpSignatureInfo signature = message.getVerifiedSignatures().get(0);
            assertEquals(new OpenPgpV4Fingerprint(alice).toString(), signature.getCertificateFingerprint());
            assertEquals(now.toInstant().truncatedTo(ChronoUnit.SECONDS), signature.getCreationTime());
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

        assertFalse(decrypt(message, MALLORY).getMetadata().isVerifiedSigned());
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

    /**
     * Mallory adds the key of Alice to her own key, without a signature of Alice. Otherwise she could send a message of Alice
     * as her own one.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void foreignSigningSubkeyTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        PGPPublicKeyRing aliceCertificate = alice.toCertificate();
        Date creation = new Date(now.getTime() - 100 * DAY);
        Date later = new Date(now.getTime() - 50 * DAY);
        PGPPublicKeyRing certificate = OpenPgpPackets.addDirectKeySignature(mallory.toCertificate(), mallory, creation, 0);

        PGPPublicKeyRing withSubkey = OpenPgpPackets.addForeignSubkey(certificate, mallory, aliceCertificate.getPublicKey(),
                creation);
        assertNotVerifiedAsMessageOfMallory(withSubkey);
        assertNotVerifiedAsMessageOfMallory(OpenPgpPackets.addForeignSubkey(certificate, mallory,
                aliceCertificate.getPublicKey(), creation, KeyFlags.SIGN_DATA));

        // Contradictory flags must not make a difference.
        for (int[] keyFlags : new int[][] { { KeyFlags.SIGN_DATA }, { 0, KeyFlags.SIGN_DATA }, { KeyFlags.SIGN_DATA, 0 } }) {
            assertNotVerifiedAsMessageOfMallory(OpenPgpPackets.addForeignSubkey(withSubkey, mallory,
                    aliceCertificate.getPublicKey(), later, keyFlags));
        }
    }

    private void assertNotVerifiedAsMessageOfMallory(PGPPublicKeyRing certificateOfMallory)
            throws IOException, MissingUserIdOnKeyException, PGPException {
        store.deletePublicKeyRing(MALLORY, new OpenPgpV4Fingerprint(mallory));
        learnCertificate(MALLORY, certificateOfMallory);
        assertFalse(isVerified(MALLORY, alice, now));
        assertTrue(isVerified(MALLORY, mallory, now));
        assertTrue(isVerified(ALICE, alice, now));
    }

    @Test
    public void modifiedMessageTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(alice, content, now), literalData(content)));
        assertTrue(decrypt(message, ALICE).getMetadata().isVerifiedSigned());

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

    @Test
    public void messageWithoutOwnKeyTest() throws IOException, PGPException, XmlPullParserException {
        store.deleteSecretKeyRing(BOB, new OpenPgpV4Fingerprint(bob));
        assertNull(store.getSecretKeysOf(BOB));

        byte[] content = bytes(new SignElement(Collections.singleton(BOB), now, payload()));
        PainlessOpenPgpMessage message = decrypt(concat(signature(alice, content, now), literalData(content)), ALICE);
        assertEquals(OpenPgpMessage.State.sign, message.getState());
        assertTrue(message.getMetadata().isVerifiedSigned());

        // The exception tells the reason.
        byte[] encrypted = encryptToBob(literalData(signcrypt()));
        assertThrows(MissingDecryptionMethodException.class, () -> decrypt(encrypted, ALICE));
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

    /**
     * Another client, whose clock is ahead, added a User ID. Bouncy Castle uses the first User ID, even if it is not valid yet.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void userIdOfTheNearFutureTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        Date creation = new Date(now.getTime() - 9 * DAY);
        Date ahead = new Date(now.getTime() + 3 * 60 * 1000);
        String[] userIds = { "Carol", "xmpp:" + carol };
        for (String newUserId : userIds) {
            PGPSecretKeyRing key = OpenPgpPackets.generateKey("Carol", creation, 0);
            PGPPublicKeyRing certificate = withoutUserId(key.toCertificate(), "Carol");
            certificate = OpenPgpPackets.certify(certificate, key, newUserId, ahead, 0);
            certificate = OpenPgpPackets.certify(certificate, key, newUserId.equals(userIds[0]) ? userIds[1] : userIds[0],
                    creation, 0);
            assertEquals(newUserId, certificate.getPublicKey().getUserIDs().next());

            learnCertificate(carol, certificate);
            assertTrue(isVerified(carol, key, now), newUserId);
            assertFalse(OpenPgpKeyUtil.getUsableSigningKeys(PGPSecretKeyRing.replacePublicKeys(key, certificate)).isEmpty(),
                    newUserId);
        }
    }

    @Test
    public void certificationIsValidUntilItExpiresTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        String userId = "xmpp:" + carol;
        Date creation = new Date(now.getTime() - 60 * 60 * 1000);
        PGPSecretKeyRing key = OpenPgpPackets.generateKey(carol, creation, 0);
        PGPPublicKeyRing certificate = withoutUserId(key.toCertificate(), userId);

        learnCertificate(carol, OpenPgpPackets.certify(certificate, key, userId, creation, 0, 63 * 60));
        assertTrue(isVerified(carol, key, now));

        BareJid dave = JidCreate.entityBareFromOrThrowUnchecked("dave@example.org");
        PGPSecretKeyRing keyOfDave = OpenPgpPackets.generateKey(dave, creation, 0);
        PGPPublicKeyRing expired = OpenPgpPackets.certify(withoutUserId(keyOfDave.toCertificate(), "xmpp:" + dave), keyOfDave,
                "xmpp:" + dave, creation, 0, 59 * 60);
        assertThrows(MissingUserIdOnKeyException.class, () -> learnCertificate(dave, expired));
    }

    private static PGPPublicKeyRing withoutUserId(PGPPublicKeyRing certificate, String userId) {
        return PGPPublicKeyRing.insertPublicKey(certificate,
                PGPPublicKey.removeCertification(certificate.getPublicKey(), userId));
    }

    @Test
    public void signatureMadeAfterKeyExpiredTest() throws IOException, MissingUserIdOnKeyException, PGPException,
            XmlPullParserException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        Date expiration = new Date(now.getTime() - 5 * DAY);
        PGPSecretKeyRing expiredKey = OpenPgpPackets.generateKey(carol, new Date(now.getTime() - 10 * DAY),
                5 * DAY / 1000);
        learnKey(carol, expiredKey);

        assertTrue(isVerified(carol, expiredKey, new Date(now.getTime() - 6 * DAY)));
        assertTrue(isVerified(carol, expiredKey, expiration));
        assertFalse(isVerified(carol, expiredKey, new Date(expiration.getTime() + 1000)));
        assertFalse(isVerified(carol, expiredKey, now));

        // The other signature is still valid.
        PGPSecretKeyRing currentKey = OpenPgpPackets.generateKey(carol, new Date(now.getTime() - 6 * DAY), 0);
        store.importPublicKey(carol, currentKey.toCertificate());
        Map<OpenPgpV4Fingerprint, Date> announced = new HashMap<>();
        announced.put(new OpenPgpV4Fingerprint(expiredKey), now);
        announced.put(new OpenPgpV4Fingerprint(currentKey), now);
        store.setAnnouncedFingerprintsOf(carol, announced);
        byte[] content = signcrypt();
        PainlessOpenPgpMessage message = decrypt(encryptToBob(concat(signature(expiredKey, content, now),
                signature(currentKey, content, now), literalData(content))), carol);
        assertEquals(OpenPgpMessage.State.signcrypt, message.getState());
        assertTrue(message.getMetadata().isVerifiedSignedBy(currentKey.toCertificate()));
        assertFalse(message.getMetadata().isVerifiedSignedBy(expiredKey.toCertificate()));
    }

    /**
     * Only the latest direct-key signature or certification of the first User ID counts, unless this User ID is revoked.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void extendedExpirationTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        String mail = "Carol <carol@example.org>";
        String jid = "xmpp:" + carol;
        Date creation = new Date(now.getTime() - 100 * DAY);
        Date expired = new Date(now.getTime() - 45 * DAY);
        Date extension = new Date(now.getTime() - 40 * DAY);
        long oldLifetime = 50 * DAY / 1000;
        long newLifetime = 300 * DAY / 1000;

        for (long lifetime : new long[] { 0, newLifetime }) {
            PGPSecretKeyRing key = OpenPgpPackets.generateKey(mail, creation, oldLifetime);
            PGPPublicKeyRing certificate = OpenPgpPackets.certify(key.toCertificate(), key, jid, creation, oldLifetime);
            certificate = OpenPgpPackets.certify(certificate, key, jid, extension, lifetime);
            learnCertificate(carol, certificate);
            assertFalse(isVerified(carol, key, now));
            learnCertificate(carol, OpenPgpPackets.revokeUserId(certificate, key, mail, extension));
            assertFalse(isVerified(carol, key, expired));
            assertTrue(isVerified(carol, key, now));

            key = OpenPgpPackets.generateKey(carol, creation, oldLifetime);
            certificate = OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, creation, oldLifetime);
            learnCertificate(carol, OpenPgpPackets.certify(certificate, key, jid, extension, lifetime));
            assertFalse(isVerified(carol, key, expired));
            assertTrue(isVerified(carol, key, now));
        }

        PGPSecretKeyRing key = OpenPgpPackets.generateKey(carol, creation, oldLifetime);
        learnCertificate(carol, OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, extension, newLifetime));
        assertTrue(isVerified(carol, key, now));

        // The clock of the contact is ahead when the expiration is extended.
        Date ahead = new Date(now.getTime() + 60 * 1000);
        key = OpenPgpPackets.generateKey(carol, creation, oldLifetime);
        learnCertificate(carol, OpenPgpPackets.certify(key.toCertificate(), key, jid, ahead, newLifetime));
        assertTrue(isVerified(carol, key, ahead));
    }

    /**
     * PGPainless only changes the certification of the primary User ID when it sets another expiration date, and states no
     * date in the certification of an added User ID.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void expirationChangedByPgpainlessTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        SecretKeyRingProtector protector = SecretKeyRingProtector.unprotectedKeys();
        Date creation = new Date(now.getTime() - 100 * DAY);
        long lifetime = 50 * DAY / 1000;
        for (boolean hasDateInBothCertifications : new boolean[] { false, true }) {
            PGPSecretKeyRing key = OpenPgpPackets.generateKey("Carol <carol@example.org>", creation, lifetime);
            if (hasDateInBothCertifications) {
                key = PGPSecretKeyRing.replacePublicKeys(key,
                        OpenPgpPackets.certify(key.toCertificate(), key, "xmpp:" + carol, creation, lifetime));
            } else {
                key = PGPainless.modifyKeyRing(key, new Date(now.getTime() - 90 * DAY))
                        .addUserId("xmpp:" + carol, protector)
                        .done().getPGPSecretKeyRing();
            }
            learnKey(carol, key);
            assertTrue(isVerified(carol, key, new Date(now.getTime() - 60 * DAY)));
            assertFalse(isVerified(carol, key, now));

            learnKey(carol, PGPainless.modifyKeyRing(key, new Date(now.getTime() - 40 * DAY))
                    .setExpirationDate(new Date(now.getTime() - 20 * DAY), protector)
                    .done().getPGPSecretKeyRing());
            assertTrue(isVerified(carol, key, new Date(now.getTime() - 30 * DAY)));
            assertFalse(isVerified(carol, key, now));
        }
    }

    @Test
    public void expirationInDirectKeySignatureTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        Date creation = new Date(now.getTime() - 100 * DAY);
        PGPSecretKeyRing key = OpenPgpPackets.generateKey(carol, creation, 0);
        learnCertificate(carol, OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, creation, 50 * DAY / 1000));

        assertTrue(isVerified(carol, key, new Date(now.getTime() - 60 * DAY)));
        assertFalse(isVerified(carol, key, now));
    }

    /**
     * A direct-key signature may have another purpose than to change the expiration. GnuPG still uses the date in the
     * certification in this case, but PGPainless 2.0 does not, unless the direct-key signature itself expired.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void directKeySignatureWithoutExpirationTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        Date creation = new Date(now.getTime() - 100 * DAY);
        Date newer = new Date(now.getTime() - 60 * DAY);
        PGPSecretKeyRing key = OpenPgpPackets.generateKey(carol, creation, 50 * DAY / 1000);
        learnCertificate(carol, OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, newer, 0));
        assertTrue(isVerified(carol, key, now));

        key = OpenPgpPackets.generateKey(carol, creation, 50 * DAY / 1000);
        learnCertificate(carol, OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, newer, 0, 30 * DAY / 1000));
        assertTrue(isVerified(carol, key, new Date(now.getTime() - 40 * DAY)));
        assertFalse(isVerified(carol, key, now));
    }

    /**
     * A subclass of OpenPgpContact may return other keys than the ones with the User ID of the contact.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void keyWithoutUserIdOfSenderTest() throws IOException, PGPException {
        Date creation = new Date(now.getTime() - 100 * DAY);
        PGPSecretKeyRing key = OpenPgpPackets.generateKey("Alice", creation, 0);
        PGPPublicKeyRing expiredCertificate = OpenPgpPackets.addDirectKeySignature(key.toCertificate(), key, creation,
                50 * DAY / 1000);
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(key, content, now), literalData(content)));

        for (PGPPublicKeyRing certificate : Arrays.asList(key.toCertificate(), expiredCertificate)) {
            OpenPgpContact sender = new OpenPgpContact(ALICE, store) {
                @Override
                public PGPPublicKeyRingCollection getAnnouncedPublicKeys() {
                    return new PGPPublicKeyRingCollection(Collections.singletonList(certificate));
                }
            };
            PainlessOpenPgpMessage decrypted = new PainlessOpenPgpProvider(store).decryptAndOrVerify(connection,
                    new OpenPgpElement(Base64.encodeToString(message)), new OpenPgpSelf(BOB, store), sender);
            assertEquals(!certificate.equals(expiredCertificate), decrypted.getMetadata().isVerifiedSigned());
        }
    }

    private boolean isVerified(BareJid sender, PGPSecretKeyRing signer, Date creation) throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(signer, content, creation), literalData(content)));
        return decrypt(message, sender).getMetadata().isVerifiedSigned();
    }

    /**
     * Without a connection, only the keys in the store are used.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void messageIsDecryptedWithoutConnectionTest() throws IOException, PGPException {
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(alice, content, now), literalData(content)));
        assertTrue(decrypt(message, ALICE, null).isVerified());

        // The key is stored, but not announced.
        store.setAnnouncedFingerprintsOf(ALICE, Collections.emptyMap());
        assertTrue(decrypt(message, ALICE, null).isVerified());

        BareJid unknown = JidCreate.bareFromOrThrowUnchecked("unknown@example.org");
        PainlessOpenPgpMessage decrypted = decrypt(message, unknown, null);
        assertFalse(decrypted.isVerified());
        assertArrayEquals(content, decrypted.getContentBytes());
    }

    /**
     * Alice signs with a key that is stored, but not announced, and nobody answers the attempt to update her keys.
     *
     * @throws IOException if an I/O error occurs.
     * @throws MissingUserIdOnKeyException if a key can not be imported.
     * @throws PGPException if a message can not be created or processed.
     */
    @Test
    public void storedKeysAreUsedIfUpdateFailsTest() throws IOException, MissingUserIdOnKeyException, PGPException {
        store.setAnnouncedFingerprintsOf(ALICE, Collections.emptyMap());
        assertTrue(isVerified(ALICE, alice, now));

        learnKey(ALICE, OpenPgpPackets.generateKey(ALICE, new Date(now.getTime() - DAY), 0));
        assertTrue(isVerified(ALICE, alice, now));

        // The result must not depend on the order of the signatures.
        byte[] content = signcrypt();
        byte[] signature = signature(alice, content, now);
        byte[] unknownSignature = signature(OpenPgpPackets.generateKey(ALICE, new Date(now.getTime() - DAY), 0), content,
                now);
        assertTrue(decrypt(encryptToBob(concat(signature, unknownSignature, literalData(content))), ALICE)
                .getMetadata().isVerifiedSigned());
        assertTrue(decrypt(encryptToBob(concat(unknownSignature, signature, literalData(content))), ALICE)
                .getMetadata().isVerifiedSigned());
    }

    @Test
    public void unsignedMessageIsDecryptedIfKeyListIsInvalidTest() throws IOException, PGPException {
        BareJid carol = JidCreate.entityBareFromOrThrowUnchecked("carol@example.org");
        OpenPgpContact sender = new OpenPgpContact(carol, store) {
            @Override
            public void updateKeys(XMPPConnection connection) throws IOException {
                throw new IOException("Too many keys");
            }
        };

        PainlessOpenPgpMessage message = decrypt(encryptToBob(literalData(signcrypt())), sender);
        assertTrue(message.getMetadata().isEncrypted());
        assertFalse(message.getMetadata().getHasSignature());
        // There is no answer.
        assertThrows(PGPException.class, () -> decrypt(encryptToBob(literalData(signcrypt())), carol));
    }

    @Test
    public void interruptFlagIsKeptTest() throws IOException, PGPException {
        OpenPgpContact sender = new OpenPgpContact(ALICE, store) {
            @Override
            public void updateKeys(XMPPConnection connection) throws InterruptedException {
                throw new InterruptedException();
            }
        };
        byte[] content = signcrypt();
        byte[] message = encryptToBob(concat(signature(mallory, content, now), literalData(content)));

        assertFalse(decrypt(message, sender).getMetadata().isVerifiedSigned());
        assertTrue(Thread.interrupted());

        store.setAnnouncedFingerprintsOf(ALICE, Collections.emptyMap());
        assertThrows(PGPException.class, () -> decrypt(message, sender));
        assertTrue(Thread.interrupted());
    }

    private void learnKey(BareJid owner, PGPSecretKeyRing key)
            throws IOException, MissingUserIdOnKeyException, PGPException {
        learnCertificate(owner, key.toCertificate());
    }

    private void learnCertificate(BareJid owner, PGPPublicKeyRing certificate)
            throws IOException, MissingUserIdOnKeyException, PGPException {
        store.importPublicKey(owner, certificate);
        store.setAnnouncedFingerprintsOf(owner, Collections.singletonMap(new OpenPgpV4Fingerprint(certificate), now));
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

    private PainlessOpenPgpMessage decrypt(byte[] message, BareJid sender) throws IOException, PGPException {
        return decrypt(message, sender, connection);
    }

    private PainlessOpenPgpMessage decrypt(byte[] message, BareJid sender, XMPPConnection connection)
                    throws IOException, PGPException {
        OpenPgpDecryptionRequest request = new OpenPgpDecryptionRequest(connection, null,
                new OpenPgpElement(Base64.encodeToString(message)), sender, BOB);
        try {
            return checked(new PainlessOpenPgpProvider(store).decryptAndOrVerify(request));
        } catch (OpenPgpException e) {
            // The tests check why a message is refused.
            if (e.getCause() instanceof PGPException) {
                throw (PGPException) e.getCause();
            }
            throw assertInstanceOf(IOException.class, e.getCause());
        }
    }

    private PainlessOpenPgpMessage decrypt(byte[] message, OpenPgpContact sender) throws IOException, PGPException {
        return checked(new PainlessOpenPgpProvider(store).decryptAndOrVerify(connection,
                new OpenPgpElement(Base64.encodeToString(message)),
                new OpenPgpSelf(BOB, store), sender));
    }

    private static PainlessOpenPgpMessage checked(PainlessOpenPgpMessage decrypted) {
        // OpenPgpManager only looks at the former.
        assertEquals(decrypted.isVerified(), decrypted.getMetadata().isVerifiedSigned());
        return decrypted;
    }
}
