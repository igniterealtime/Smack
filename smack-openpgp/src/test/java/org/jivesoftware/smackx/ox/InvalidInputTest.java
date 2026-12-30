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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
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

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.CompressionAlgorithm;
import org.pgpainless.algorithm.DocumentSignatureType;
import org.pgpainless.encryption_signing.EncryptionOptions;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.encryption_signing.SigningOptions;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * Tests that messages and keys of others can not do any harm.
 */
public class InvalidInputTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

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
    private OpenPgpProvider bobProvider;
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
        // Keys that are generated after the creation of the options are considered to be not yet valid.
        SigningOptions signingOptions = new SigningOptions();
        for (PGPSecretKeyRing unknownKey : unknownKeys) {
            signingOptions.addInlineSignature(bobStore.getKeyRingProtector(), unknownKey,
                    DocumentSignatureType.BINARY_DOCUMENT);
        }
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream signingStream = PGPainless.encryptAndOrSign()
                .onOutputStream(message)
                .withOptions(ProducerOptions.sign(signingOptions).setAsciiArmor(false));
        signingStream.write("Hello World!".getBytes(StandardCharsets.UTF_8));
        signingStream.close();

        OpenPgpContact contact = bobStore.getOpenPgpContact(ALICE);
        OpenPgpContact firstSender = new OpenPgpMessageSender(contact);
        OpenPgpContact secondSender = new OpenPgpMessageSender(contact);

        OpenPgpMessage decrypted = decryptAsBob(message.toByteArray(), firstSender);
        assertTrue(decrypted.getMetadata().isSigned());
        assertFalse(decrypted.getMetadata().isVerified());
        assertNotNull(connection.getSentPacket(0));
        assertNull(connection.getSentPacket(0));

        // This message was received before the previous request, hence it must not wait for the timeout again.
        decrypted = decryptAsBob(message.toByteArray(), secondSender);
        assertFalse(decrypted.getMetadata().isVerified());
        assertNull(connection.getSentPacket(0));

        // The server may respond again.
        decrypted = decryptAsBob(message.toByteArray(), new OpenPgpMessageSender(contact));
        assertFalse(decrypted.getMetadata().isVerified());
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
        aliceStore.deleteSecretKeyRing(ALICE, new OpenPgpV4Fingerprint(aliceCertificate));
        OpenPgpSelf alice = new OpenPgpSelf(ALICE, aliceStore);
        Set<OpenPgpContact> recipients = Collections.singleton(aliceStore.getOpenPgpContact(BOB));
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
        OpenPgpProvider provider = new PainlessOpenPgpProvider(aliceStore);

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

    private byte[] compressedMessage(int size) throws Exception {
        EncryptionOptions encryptionOptions = EncryptionOptions.encryptCommunications()
                .addRecipients(bobStore.getPublicKeysOf(BOB));
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream encryptionStream = PGPainless.encryptAndOrSign()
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
        SigningOptions signingOptions = new SigningOptions().addDetachedSignature(aliceStore.getKeyRingProtector(),
                aliceStore.getSecretKeysOf(ALICE).iterator().next(), DocumentSignatureType.BINARY_DOCUMENT);
        EncryptionStream signingStream = PGPainless.encryptAndOrSign()
                .onOutputStream(new ByteArrayOutputStream())
                .withOptions(ProducerOptions.sign(signingOptions));
        signingStream.write('x');
        signingStream.close();
        byte[] signature = signingStream.getResult().getDetachedSignatures().values().iterator().next().iterator().next()
                .getEncoded();

        ByteArrayOutputStream signatures = new ByteArrayOutputStream();
        for (int i = 0; i < 64; i++) {
            signatures.write(signature);
        }
        ByteArrayOutputStream accepted = new ByteArrayOutputStream();
        accepted.write(signatures.toByteArray());
        accepted.write(LITERAL_DATA);
        assertTrue(decryptAsBob(accepted.toByteArray()).getMetadata().isVerified());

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
        String signcrypt = signcryptElement().toXML().toString();
        OpenPgpMessage message = new OpenPgpMessage(signcrypt, OpenPgpMessage.State.crypt,
                decryptAsBob(messageFromAlice()).getMetadata());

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
        bobStore.deletePublicKeyRing(ALICE, new OpenPgpV4Fingerprint(aliceCertificate));

        OpenPgpContact contactWithoutKeys = new OpenPgpContact(ALICE, bobStore) {
            @Override
            public void updateKeys(XMPPConnection connection) {
                // The key could not be fetched.
            }
        };
        assertNull(contactWithoutKeys.getTrustedAnnouncedKeys());

        OpenPgpMessage decrypted = decryptAsBob(message, contactWithoutKeys);
        assertTrue(decrypted.getMetadata().isSigned());
        assertFalse(decrypted.getMetadata().isVerified());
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

    private OpenPgpMessage decryptAsBob(byte[] message) throws IOException, PGPException {
        return decryptAsBob(message, bobStore.getOpenPgpContact(ALICE));
    }

    private OpenPgpMessage decryptAsBob(byte[] message, OpenPgpContact sender) throws IOException, PGPException {
        OpenPgpElement element = new OpenPgpElement(Base64.encodeToString(message));
        return bobProvider.decryptAndOrVerify(connection, element, new OpenPgpSelf(BOB, bobStore), sender);
    }

    @SuppressWarnings("JavaUtilDate")
    private static void importCertificate(OpenPgpStore store, BareJid owner, PGPPublicKeyRing certificate)
            throws Exception {
        OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(certificate);
        store.importPublicKey(owner, certificate);
        store.setAnnouncedFingerprintsOf(owner, Collections.singletonMap(fingerprint, new Date()));
        store.getOpenPgpContact(owner).trust(fingerprint);
    }
}
