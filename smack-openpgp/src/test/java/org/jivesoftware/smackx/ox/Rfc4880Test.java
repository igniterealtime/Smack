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
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.api.EncryptedDataPacketType;
import org.bouncycastle.util.io.Streams;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.AlgorithmSuite;
import org.pgpainless.algorithm.Feature;
import org.pgpainless.algorithm.HashAlgorithm;
import org.pgpainless.decryption_verification.ConsumerOptions;
import org.pgpainless.decryption_verification.DecryptionStream;
import org.pgpainless.decryption_verification.SignatureVerification;
import org.pgpainless.encryption_signing.EncryptionOptions;
import org.pgpainless.encryption_signing.EncryptionStream;
import org.pgpainless.encryption_signing.ProducerOptions;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.policy.Policy;

/**
 * Tests that we only send what is specified in RFC 4880, which XEP-0373 is based on.
 */
public class Rfc4880Test extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

    private final PGPainless api = PGPainless.getInstance();

    @TempDir
    private Path directory;

    private OpenPgpStore aliceStore;
    private OpenPgpStore bobStore;
    private PGPSecretKeyRing bobKey;

    /**
     * The keys are generated with the defaults of PGPainless 2.x, hence they announce support for version 2 of the
     * Symmetrically Encrypted Integrity Protected Data packet.
     *
     * @throws Exception if an exception occurs.
     */
    @BeforeEach
    public void setUp() throws Exception {
        aliceStore = new FileBasedOpenPgpStore(directory.resolve("alice").toFile());
        bobStore = new FileBasedOpenPgpStore(directory.resolve("bob").toFile());

        PGPSecretKeyRing aliceKey = api.generateKey().modernKeyRing("xmpp:" + ALICE).getPGPSecretKeyRing();
        bobKey = api.generateKey().modernKeyRing("xmpp:" + BOB).getPGPSecretKeyRing();

        aliceStore.importSecretKey(ALICE, aliceKey);
        bobStore.importSecretKey(BOB, bobKey);
        for (OpenPgpStore store : new OpenPgpStore[] { aliceStore, bobStore }) {
            importCertificate(store, ALICE, aliceKey.toCertificate());
            importCertificate(store, BOB, bobKey.toCertificate());
        }
    }

    @Test
    public void generatedKeyOnlySupportsModificationDetectionTest() throws Exception {
        PGPSecretKeyRing key = aliceStore.generateKeyRing(ALICE);

        assertEquals(4, key.getPublicKey().getVersion());
        KeyRingInfo info = new KeyRingInfo(key);
        assertEquals(Collections.singletonList(Feature.MODIFICATION_DETECTION),
                Feature.fromBitmask(info.getLatestUserIdCertification("xmpp:" + ALICE).getHashedSubPackets().getFeatures()
                        .getFeatures()));
        assertNull(info.getPreferredAEADCipherSuites());
        // Otherwise GnuPG is not able to extend the expiration of the key.
        assertNull(info.getLatestDirectKeySelfSignature());
    }

    @SuppressWarnings("JavaUtilDate")
    @Test
    public void sha3IsNotUsedToSignTest() throws Exception {
        AlgorithmSuite algorithmSuite = AlgorithmSuite.getDefaultAlgorithmSuite().modify()
                .overrideHashAlgorithms(HashAlgorithm.SHA3_512, HashAlgorithm.SHA512)
                .build();
        Policy policy = api.getAlgorithmPolicy().copy().withKeyGenerationAlgorithmSuite(algorithmSuite).build();
        PGPSecretKeyRing key = new PGPainless(policy).generateKey().modernKeyRing("xmpp:" + ALICE).getPGPSecretKeyRing();
        assertEquals(HashAlgorithm.SHA3_512, new KeyRingInfo(key).getPreferredHashAlgorithms().iterator().next());
        aliceStore.deleteSecretKeyRing(ALICE, OpenPgpKeyUtil.getFingerprint(aliceStore.getSecretKeysOf(ALICE).iterator().next()));
        aliceStore.importSecretKey(ALICE, key);
        importCertificate(bobStore, ALICE, key.toCertificate());

        SignElement signElement = new SignElement(Collections.singleton(BOB), new Date(),
                Collections.singletonList(new Message.Body(null, "Hello World!")));
        OpenPgpElement element = new PainlessOpenPgpProvider(aliceStore).sign(signElement,
                new OpenPgpSelf(ALICE, aliceStore)).getElement();

        List<SignatureVerification> signatures = new PainlessOpenPgpProvider(bobStore).decryptAndOrVerify(
                new DummyConnection(), element, new OpenPgpSelf(BOB, bobStore), bobStore.getOpenPgpContact(ALICE))
                .getMetadata().getVerifiedSignatures();
        assertEquals(1, signatures.size());
        assertEquals(HashAlgorithmTags.SHA512, signatures.get(0).getSignature().getHashAlgorithm());
    }

    @Test
    public void onlySeipdVersion1IsSentTest() throws Exception {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
        PainlessOpenPgpProvider aliceProvider = new PainlessOpenPgpProvider(aliceStore);
        OpenPgpSelf aliceSelf = new OpenPgpSelf(ALICE, aliceStore);
        Collection<OpenPgpContact> recipients = Collections.singleton(aliceStore.getOpenPgpContact(BOB));

        OpenPgpElement signcrypt = aliceProvider.signAndEncrypt(
                new SigncryptElement(Collections.singleton(BOB), payload), aliceSelf, recipients).getElement();
        OpenPgpElement crypt = aliceProvider.encrypt(
                new CryptElement(Collections.singleton(BOB), payload), aliceSelf, recipients).getElement();

        assertEquals(EncryptedDataPacketType.SEIPDv1, getEncryptedDataPacketType(signcrypt));
        assertEquals(EncryptedDataPacketType.SEIPDv1, getEncryptedDataPacketType(crypt));
    }

    @Test
    public void seipdVersion2CanBeReadTest() throws Exception {
        CryptElement cryptElement = new CryptElement(Collections.singleton(BOB),
                Collections.singletonList(new Message.Body(null, "Hello World!")));
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        EncryptionStream encryptionStream = api.generateMessage().onOutputStream(message)
                .withOptions(ProducerOptions.encrypt(
                        EncryptionOptions.get(api).addRecipient(api.toCertificate(bobKey.toCertificate())))
                        .setAsciiArmor(false));
        encryptionStream.write(cryptElement.toXML().toString().getBytes(StandardCharsets.UTF_8));
        encryptionStream.close();

        OpenPgpElement element = new OpenPgpElement(Base64.encodeToString(message.toByteArray()));
        assertEquals(EncryptedDataPacketType.SEIPDv2, getEncryptedDataPacketType(element));

        OpenPgpMessage decrypted = new PainlessOpenPgpProvider(bobStore).decryptAndOrVerify(new DummyConnection(), element,
                new OpenPgpSelf(BOB, bobStore), bobStore.getOpenPgpContact(ALICE));
        assertEquals(OpenPgpMessage.State.crypt, decrypted.getState());
    }

    private EncryptedDataPacketType getEncryptedDataPacketType(OpenPgpElement element) throws Exception {
        DecryptionStream decryptionStream = api.processMessage()
                .onInputStream(new ByteArrayInputStream(Base64.decode(element.getEncryptedBase64MessageContent())))
                .withOptions(ConsumerOptions.get(api).addDecryptionKey(api.toKey(bobKey)));
        Streams.drain(decryptionStream);
        decryptionStream.close();
        return decryptionStream.getMetadata().getEncryptionMechanism().getMode();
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
