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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.bcpg.CompressionAlgorithmTags;
import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.openpgp.PGPCompressedDataGenerator;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.PGPSignatureGenerator;
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.CompressionAlgorithm;
import org.pgpainless.algorithm.DocumentSignatureType;
import org.pgpainless.algorithm.KeyFlag;
import org.pgpainless.encryption_signing.EncryptionOptions;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.encryption_signing.SigningOptions;
import org.pgpainless.key.generation.KeySpec;
import org.pgpainless.key.generation.type.KeyType;
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve;
import org.pgpainless.key.protection.SecretKeyRingProtector;
import org.pgpainless.util.Passphrase;

/**
 * Tests that messages and keys of others can not do any harm.
 */
public class InvalidInputTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

    private static final byte[] MARKER_PACKET = { (byte) 0xca, 3, 'P', 'G', 'P' };
    private static final byte[] LITERAL_DATA = { (byte) 0xcb, 7, 'b', 0, 0, 0, 0, 0, 'x' };

    // A version 6 key (RFC 9580), which has the User ID "xmpp:one@exampleone.org" and does not expire.
    private static final String ALICE_VERSION_6_KEY =
            "lEsGay52JhsAAAAgNpQ9Ygne7oaBrPlqMpHzl53c9egnGavuCtC6gjBapXcAPq1SQYLlF+vOzDRsSdkIsqa4UQZ8QXJqonOq"
            + "I9cy+4HCuQYfGwoAAABKBYJrLnYmIqEGMCuwnUw4AUOeiBqHh7oSapjYB8D9kkChcASMdLa7dCoCmwMFFQoJCAsFFgIDAQAE"
            + "CwkIBwknCQEJAgkDCAECngkAAAAAJmsglBtTi2F8bB7jMgftXUXTBOPkOvYkQEd0/E57JMtZJ/qDiLflrTBwM9/LhWR8CXsK"
            + "ohDlbTqBMpPTAjNXfWWSJh6D5clizjF7e9yTW5UL1l/b3lTOK77By9+AO02wNFsKtBd4bXBwOm9uZUBleGFtcGxlb25lLm9y"
            + "Z8K8BhMbCgAAAE0FgmsudiYioQYwK7CdTDgBQ56IGoeHuhJqmNgHwP2SQKFwBIx0trt0KgKbAwUVCgkICwUWAgMBAAQLCQgH"
            + "CScJAQkCCQMIAQKeCQKZAQAAAACSzyAbKAM7Ivg6acvWkJGwifGIXbuYS4Ve1q3XVdddfmAU0+EHdDTDgcX7YgZmwHFTFsG/"
            + "9IWJvgjEZYLWFil+17VyzX1UvOi0UhKira/h+ywU62dZbmsbMp3xRp3M+OLaVgScSwZrLnYmGQAAACAkV71Msp6im2O9/tas"
            + "dsV3F6Wl18A2kadB/QDuHsT1UAAYSongMWkImqMQ5p+uAbTnOZU0oP/TCaeEOTpPRCK0esKbBhgbCgAAACwioQYwK7CdTDgB"
            + "Q56IGoeHuhJqmNgHwP2SQKFwBIx0trt0KgWCay52JgKbDAAAAACpWiCAoVRgVpBBQX+86L5Ax0liO05jaDTWeotZnWuUMkP3"
            + "dTLypon4XmijuWYUpeRSq/+aK3fH9V3FWgB5VmSNW/pSj6s0JlVUl0p0SFEfI1NxeqaQsd0eTmI+Sq70Dhlxdgw=";

    @TempDir
    private Path directory;

    private DummyConnection connection;
    private OpenPgpStore aliceStore;
    private OpenPgpStore bobStore;
    private PainlessOpenPgpProvider bobProvider;
    private PGPPublicKeyRing aliceCertificate;

    @BeforeEach
    public void setUp() throws Exception {
        connection = new DummyConnection();
        // Nobody answers the attempt to look up further keys.
        connection.setReplyTimeout(100);
        connection.connect().login();
        TopLevelStreamElement sentPacket;
        do {
            sentPacket = connection.getSentPacket(0);
        } while (sentPacket != null);

        aliceStore = new FileBasedOpenPgpStore(directory.resolve("alice").toFile());
        bobStore = new FileBasedOpenPgpStore(directory.resolve("bob").toFile());
        bobProvider = new PainlessOpenPgpProvider(bobStore);

        PGPSecretKeyRing aliceKey = aliceStore.generateKeyRing(ALICE);
        PGPSecretKeyRing bobKey = bobStore.generateKeyRing(BOB);
        aliceCertificate = aliceKey.toCertificate();

        aliceStore.importSecretKey(ALICE, aliceKey);
        bobStore.importSecretKey(BOB, bobKey);
        for (OpenPgpStore store : new OpenPgpStore[] { aliceStore, bobStore }) {
            importCertificate(store, ALICE, aliceCertificate);
            importCertificate(store, BOB, bobKey.toCertificate());
        }
    }

    /**
     * The sender chooses the number of signatures.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void missingKeysAreFetchedOnceTest() throws Exception {
        List<PGPSecretKeyRing> unknownKeys = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            unknownKeys.add(aliceStore.generateKeyRing(ALICE));
        }
        byte[] message = signedMessage(unknownKeys);

        OpenPgpDecryptionRequest firstRequest = requestOfBob(message);
        OpenPgpDecryptionRequest secondRequest = requestOfBob(message);

        PainlessOpenPgpMessage decrypted = bobProvider.decryptAndOrVerify(firstRequest);
        assertTrue(decrypted.getMetadata().getHasSignature());
        assertFalse(decrypted.getMetadata().isVerifiedSigned());
        assertNotNull(connection.getSentPacket(0));
        assertNull(connection.getSentPacket(0));

        // This message was received before the previous request, hence it must not wait for the timeout again.
        decrypted = bobProvider.decryptAndOrVerify(secondRequest);
        assertFalse(decrypted.getMetadata().isVerifiedSigned());
        assertNull(connection.getSentPacket(0));

        // The server may respond again.
        decrypted = bobProvider.decryptAndOrVerify(requestOfBob(message));
        assertFalse(decrypted.getMetadata().isVerifiedSigned());
        assertNotNull(connection.getSentPacket(0));
    }

    /**
     * Do not surprise applications with an unchecked exception.
     *
     * @throws Exception if an exception occurs.
     */
    @SuppressWarnings("JavaUtilDate")
    @Test
    public void ownKeyIsMissingTest() throws Exception {
        aliceStore.deleteSecretKeyRing(ALICE, OpenPgpKeyUtil.getFingerprint(aliceCertificate));
        OpenPgpSelf alice = new OpenPgpSelf(ALICE, aliceStore);
        Set<OpenPgpContact> recipients = Collections.singleton(aliceStore.getOpenPgpContact(BOB));
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
        PainlessOpenPgpProvider provider = new PainlessOpenPgpProvider(aliceStore);

        List<PGPException> exceptions = Arrays.asList(
                assertThrows(PGPException.class, () -> provider.signAndEncrypt(signcryptElement(), alice, recipients)),
                assertThrows(PGPException.class, () -> provider.sign(new SignElement(Collections.singleton(BOB), new Date(),
                        payload), alice)),
                assertThrows(PGPException.class, () -> provider.encrypt(new CryptElement(Collections.singleton(BOB), payload),
                        alice, recipients)));
        for (PGPException exception : exceptions) {
            assertTrue(exception.getMessage().startsWith("There is no "), exception.getMessage());
            assertTrue(exception.getMessage().contains(ALICE), exception.getMessage());
        }
    }

    @Test
    public void keyInsteadOfMessageTest() throws Exception {
        // A key is a valid sequence of OpenPGP packets, but not a valid OpenPGP message.
        byte[] key = aliceCertificate.getEncoded();
        assertThrows(PGPException.class, () -> decryptAsBob(key));
    }

    @Test
    public void messageFollowedByLiteralDataTest() throws Exception {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        message.write(messageFromAlice());
        message.write(LITERAL_DATA);

        assertThrows(PGPException.class, () -> decryptAsBob(message.toByteArray()));
    }

    @Test
    public void truncatedMessageTest() throws Exception {
        byte[] message = messageFromAlice();
        assertThrows(IOException.class, () -> decryptAsBob(Arrays.copyOf(message, message.length - 30)));
    }

    @Test
    public void version6KeyIsRejectedTest() throws Exception {
        PGPSecretKeyRing key = new PGPSecretKeyRing(Base64.decode(ALICE_VERSION_6_KEY), new BcKeyFingerprintCalculator());
        assertEquals(6, key.getPublicKey().getVersion());

        OpenPgpStore store = new FileBasedOpenPgpStore(directory.resolve("carol").toFile());
        // BOB is not the owner of the key according to its User ID.
        for (BareJid owner : new BareJid[] { ALICE, BOB }) {
            assertThrows(PGPException.class, () -> store.importPublicKey(owner, key.toCertificate()));
            assertThrows(PGPException.class, () -> store.importSecretKey(owner, key));

            assertNull(store.getPublicKeysOf(owner));
            assertNull(store.getSecretKeysOf(owner));
            assertFalse(store.getOpenPgpContact(owner).hasUndecidedKeys());
        }
    }

    /**
     * The key may be part of the store of an application, or was imported by an older version of Smack.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a key or a message can not be processed.
     */
    @Test
    public void signatureOfVersion6KeyIsNotVerifiedTest() throws IOException, PGPException {
        PGPSecretKeyRing key = new PGPSecretKeyRing(Base64.decode(ALICE_VERSION_6_KEY), new BcKeyFingerprintCalculator());
        OpenPgpContact sender = new OpenPgpContact(ALICE, bobStore) {
            @Override
            public PGPPublicKeyRingCollection getAnyPublicKeys() {
                return new PGPPublicKeyRingCollection(Collections.singleton(key.toCertificate()));
            }
        };

        PainlessOpenPgpMessage message = decryptAsBob(signedMessage(Collections.singletonList(key)), sender);
        assertTrue(message.getMetadata().getHasSignature());
        assertFalse(message.isVerified());
        assertFalse(message.getMetadata().isVerifiedSigned());
    }

    /**
     * The secret key may also be part of the store.
     *
     * @throws IOException if an I/O error occurs.
     * @throws PGPException if a key or a message can not be processed.
     */
    @Test
    @SuppressWarnings("JavaUtilDate")
    public void version6KeyIsNotUsedToSignTest() throws IOException, PGPException {
        PGPSecretKeyRing version6Key = new PGPSecretKeyRing(Base64.decode(ALICE_VERSION_6_KEY), new BcKeyFingerprintCalculator());
        Date creation = new Date(version6Key.getPublicKey().getCreationTime().getTime() - 24 * 60 * 60 * 1000L);
        PGPSecretKeyRing olderKey = OpenPgpPackets.generateKey(ALICE, creation, 0);
        OpenPgpSelf self = new OpenPgpSelf(ALICE, aliceStore) {
            @Override
            public PGPSecretKeyRingCollection getSecretKeys() {
                return new PGPSecretKeyRingCollection(Arrays.asList(olderKey, version6Key));
            }
        };

        assertTrue(OpenPgpKeyUtil.getUsableSigningKeys(version6Key).isEmpty());
        assertEquals(OpenPgpKeyUtil.getFingerprint(olderKey), self.getSigningKeyFingerprint());
    }

    /**
     * A message of a few kilobytes can be decompressed to gigabytes.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void sizeOfDecompressedMessageIsLimitedTest() throws Exception {
        byte[] accepted = compressedMessage(2 * 1024 * 1024);
        byte[] tooLarge = compressedMessage(2 * 1024 * 1024 + 1);
        assertTrue(tooLarge.length < 100 * 1024);

        assertNotNull(decryptAsBob(accepted));
        assertThrows(IOException.class, () -> decryptAsBob(tooLarge));
    }

    /**
     * This is not covered by the limit for the content, as PGPainless reads the packets in front of it first.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void sizeOfPacketsInFrontOfContentIsLimitedTest() throws Exception {
        assertNotNull(decryptAsBob(messageWithMarkerPackets(100)));

        byte[] tooLarge = messageWithMarkerPackets(600 * 1000);
        assertTrue(tooLarge.length < 100 * 1024);
        // The type of the exception depends on the version of PGPainless.
        Exception exception = assertThrows(Exception.class, () -> decryptAsBob(tooLarge));
        assertFalse(exception instanceof RuntimeException);
    }

    @SuppressWarnings("JavaUtilDate")
    private byte[] messageWithMarkerPackets(int numberOfMarkerPackets) throws Exception {
        SignElement signElement = new SignElement(Collections.singleton(BOB), new Date(),
                Collections.singletonList(new Message.Body(null, "Hello World!")));
        OpenPgpElement signedMessage = new PainlessOpenPgpProvider(aliceStore).sign(signElement,
                new OpenPgpSelf(ALICE, aliceStore)).getElement();

        ByteArrayOutputStream message = new ByteArrayOutputStream();
        PGPCompressedDataGenerator generator = new PGPCompressedDataGenerator(CompressionAlgorithmTags.ZIP);
        try (OutputStream compressedStream = generator.open(message)) {
            for (int i = 0; i < numberOfMarkerPackets; i++) {
                compressedStream.write(MARKER_PACKET);
            }
            compressedStream.write(Base64.decode(signedMessage.getEncryptedBase64MessageContent()));
        }
        return message.toByteArray();
    }

    private byte[] compressedMessage(int size) throws Exception {
        PGPainless api = PGPainless.getInstance();
        EncryptionOptions encryptionOptions = EncryptionOptions.encryptCommunications(api)
                .addRecipient(api.toCertificate(bobStore.getPublicKeysOf(BOB).iterator().next()));
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream encryptionStream = api.generateMessage()
                .onOutputStream(message)
                .withOptions(ProducerOptions.encrypt(encryptionOptions)
                        .setAsciiArmor(false)
                        .overrideCompressionAlgorithm(CompressionAlgorithm.ZIP));
        encryptionStream.write(new byte[size]);
        encryptionStream.close();
        return message.toByteArray();
    }

    /**
     * PGPainless collects the signatures in memory, and a small message can be decompressed to any number of them.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void numberOfSignaturesIsLimitedTest() throws Exception {
        PGPainless api = PGPainless.getInstance();
        SigningOptions signingOptions = SigningOptions.get(api).addDetachedSignature(aliceStore.getKeyRingProtector(),
                api.toKey(aliceStore.getSecretKeysOf(ALICE).iterator().next()), DocumentSignatureType.BINARY_DOCUMENT);
        EncryptionStream signingStream = api.generateMessage()
                .onOutputStream(new ByteArrayOutputStream())
                .withOptions(ProducerOptions.sign(signingOptions));
        signingStream.write('x');
        signingStream.close();
        byte[] signature = signingStream.getResult().getDetachedDocumentSignatures().getSignatures().get(0).getSignature()
                .getEncoded();

        ByteArrayOutputStream signatures = new ByteArrayOutputStream();
        for (int i = 0; i < 64; i++) {
            signatures.write(signature);
        }
        ByteArrayOutputStream accepted = new ByteArrayOutputStream();
        accepted.write(signatures.toByteArray());
        accepted.write(LITERAL_DATA);
        assertTrue(decryptAsBob(accepted.toByteArray()).getMetadata().isVerifiedSigned());

        ByteArrayOutputStream tooMany = new ByteArrayOutputStream();
        tooMany.write(signature);
        tooMany.write(accepted.toByteArray());
        assertThrows(PGPException.class, () -> decryptAsBob(tooMany.toByteArray()));
    }

    /**
     * The sender is able to put any content element into a message.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void contentElementDoesNotMatchStateTest() throws Exception {
        byte[] signcrypt = signcryptElement().toXML().toString().getBytes(StandardCharsets.UTF_8);
        OpenPgpMessage message = new OpenPgpMessage(signcrypt, OpenPgpMessage.State.crypt, Collections.emptyList());

        assertThrows(XmlPullParserException.class, message::getOpenPgpContentElement);
        assertThrows(XmlPullParserException.class, message::getOpenPgpContentElement);
    }

    /**
     * Alice announced a key, but it could not be fetched, or was refused.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void announcedKeyIsMissingTest() throws Exception {
        byte[] message = messageFromAlice();
        bobStore.deletePublicKeyRing(ALICE, OpenPgpKeyUtil.getFingerprint(aliceCertificate));

        OpenPgpContact contactWithoutKeys = new OpenPgpContact(ALICE, bobStore) {
            @Override
            public void updateKeys(XMPPConnection connection) {
                // The key could not be fetched.
            }
        };
        assertNull(contactWithoutKeys.getTrustedAnnouncedKeys());

        PainlessOpenPgpMessage decrypted = decryptAsBob(message, contactWithoutKeys);
        assertTrue(decrypted.getMetadata().getHasSignature());
        assertFalse(decrypted.getMetadata().isVerifiedSigned());
    }

    /**
     * A signature names the key that made it twice. Both can be different, but only one of them is protected.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void signatureOfRevokedSubkeyIsNotVerifiedTest() throws Exception {
        PGPainless api = PGPainless.getInstance();
        PGPSecretKeyRing aliceKey = aliceStore.getSecretKeysOf(ALICE).iterator().next();
        PGPSecretKey revokedKey = OpenPgpKeyUtil.getUsableSigningKeys(aliceKey).get(0);
        SecretKeyRingProtector unprotected = SecretKeyRingProtector.unprotectedKeys();
        // By default, PGPainless uses the present time, which may already be the next second after the one of the
        // signature that binds the subkey. The subkey would then not be valid.
        KeySpec keySpec = KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA)
                .setKeyCreationDate(aliceKey.getPublicKey().getCreationTime()).build();
        aliceKey = api.modify(api.toKey(aliceKey))
                .addSubKey(keySpec, Passphrase.emptyPassphrase(), unprotected)
                .revokeSubKey(revokedKey.getKeyIdentifier(), unprotected)
                .done().getPGPSecretKeyRing();
        // The time of a signature is only in seconds, and the new subkey must not be younger than the message.
        Thread.sleep(1000);
        PGPSecretKey signingKey = OpenPgpKeyUtil.getUsableSigningKeys(aliceKey).get(0);
        assertNotEquals(revokedKey.getKeyIdentifier(), signingKey.getKeyIdentifier());

        PGPPublicKey signer = signingKey.getPublicKey();
        PGPPublicKey revokedSigner = revokedKey.getPublicKey();
        assertTrue(isVerified(messageSignedBy(revokedKey, revokedSigner, revokedSigner)));

        // The server is able to change the order of the subkeys. PGPainless uses the first one that the signature names.
        List<PGPPublicKey> newKeys = new ArrayList<>();
        for (PGPPublicKey newKey : aliceKey.toCertificate()) {
            newKeys.add(Math.min(newKeys.size(), 1), newKey);
        }
        bobStore.deletePublicKeyRing(ALICE, OpenPgpKeyUtil.getFingerprint(aliceKey));
        bobStore.importPublicKey(ALICE, new PGPPublicKeyRing(newKeys));
        assertTrue(isVerified(messageSignedBy(signingKey, signer, signer)));

        assertFalse(isVerified(messageSignedBy(revokedKey, revokedSigner, revokedSigner)));
        assertFalse(isVerified(messageSignedBy(revokedKey, signer, signer)));
        assertFalse(isVerified(messageSignedBy(revokedKey, signer, revokedSigner)));
        assertFalse(isVerified(messageSignedBy(revokedKey, revokedSigner, signer)));
    }

    @SuppressWarnings("JavaUtilDate")
    private static byte[] messageSignedBy(PGPSecretKey signingKey, PGPPublicKey issuerKeyId, PGPPublicKey issuerFingerprint)
            throws Exception {
        PGPSignatureGenerator generator = new PGPSignatureGenerator(new BcPGPContentSignerBuilder(
                signingKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA512), signingKey.getPublicKey());
        generator.init(PGPSignature.BINARY_DOCUMENT, signingKey.extractPrivateKey(null));
        PGPSignatureSubpacketGenerator hashedSubpackets = new PGPSignatureSubpacketGenerator();
        hashedSubpackets.setSignatureCreationTime(false, new Date());
        generator.setHashedSubpackets(hashedSubpackets.generate());
        // The unhashed subpackets can be changed by everyone.
        PGPSignatureSubpacketGenerator unhashedSubpackets = new PGPSignatureSubpacketGenerator();
        unhashedSubpackets.setIssuerKeyID(false, issuerKeyId.getKeyID());
        unhashedSubpackets.setIssuerFingerprint(false, issuerFingerprint);
        generator.setUnhashedSubpackets(unhashedSubpackets.generate());

        ByteArrayOutputStream message = new ByteArrayOutputStream();
        generator.generateOnePassVersion(false).encode(message);
        message.write(LITERAL_DATA);
        generator.update((byte) 'x');
        generator.generate().encode(message);
        return message.toByteArray();
    }

    private boolean isVerified(byte[] message) throws IOException {
        try {
            return decryptAsBob(message).getMetadata().isVerifiedSigned();
        } catch (PGPException e) {
            return false;
        }
    }

    private byte[] signedMessage(List<PGPSecretKeyRing> keys) throws IOException, PGPException {
        PGPainless api = PGPainless.getInstance();
        // Keys that are generated after the creation of the options are considered to be not yet valid.
        SigningOptions signingOptions = SigningOptions.get(api);
        for (PGPSecretKeyRing key : keys) {
            signingOptions.addInlineSignature(bobStore.getKeyRingProtector(), api.toKey(key),
                    DocumentSignatureType.BINARY_DOCUMENT);
        }
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream signingStream = api.generateMessage()
                .onOutputStream(message)
                .withOptions(ProducerOptions.sign(signingOptions).setAsciiArmor(false));
        signingStream.write("Hello World!".getBytes(StandardCharsets.UTF_8));
        signingStream.close();
        return message.toByteArray();
    }

    private byte[] messageFromAlice() throws Exception {
        OpenPgpElement element = new PainlessOpenPgpProvider(aliceStore).signAndEncrypt(signcryptElement(),
                new OpenPgpSelf(ALICE, aliceStore), Collections.singleton(aliceStore.getOpenPgpContact(BOB))).getElement();
        return Base64.decode(element.getEncryptedBase64MessageContent());
    }

    private static SigncryptElement signcryptElement() {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
        return new SigncryptElement(Collections.singleton(BOB), payload);
    }

    private OpenPgpDecryptionRequest requestOfBob(byte[] message) {
        return new OpenPgpDecryptionRequest(connection, null, new OpenPgpElement(message), ALICE, BOB,
                        null);
    }

    private PainlessOpenPgpMessage decryptAsBob(byte[] message) throws IOException, PGPException {
        return decryptAsBob(message, bobStore.getOpenPgpContact(ALICE));
    }

    private PainlessOpenPgpMessage decryptAsBob(byte[] message, OpenPgpContact sender) throws IOException, PGPException {
        OpenPgpElement element = new OpenPgpElement(Base64.encodeToString(message));
        return bobProvider.decryptAndOrVerify(connection, element, new OpenPgpSelf(BOB, bobStore), sender);
    }

    @SuppressWarnings("JavaUtilDate")
    private static void importCertificate(OpenPgpStore store, BareJid owner, PGPPublicKeyRing certificate)
            throws Exception {
        OpenPgpV4Fingerprint fingerprint = OpenPgpKeyUtil.getFingerprint(certificate);
        store.importPublicKey(owner, certificate);
        store.setAnnouncedFingerprintsOf(owner, Collections.singletonMap(fingerprint, new Date()));
        store.getOpenPgpContact(owner).trust(fingerprint);
    }
}
