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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.ox.crypto.OpenPgpElementAndMetadata;
import org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.filebased.FileBasedOpenPgpStore;

import org.bouncycastle.bcpg.BCPGInputStream;
import org.bouncycastle.bcpg.BCPGOutputStream;
import org.bouncycastle.bcpg.ContainedPacket;
import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.bcpg.KeyIdentifier;
import org.bouncycastle.bcpg.Packet;
import org.bouncycastle.bcpg.PacketFormat;
import org.bouncycastle.bcpg.PublicSubkeyPacket;
import org.bouncycastle.bcpg.SignaturePacket;
import org.bouncycastle.bcpg.SignatureSubpacket;
import org.bouncycastle.bcpg.SignatureSubpacketTags;
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags;
import org.bouncycastle.bcpg.sig.EmbeddedSignature;
import org.bouncycastle.bcpg.sig.IssuerKeyID;
import org.bouncycastle.bcpg.sig.KeyFlags;
import org.bouncycastle.bcpg.sig.RevocationReasonTags;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.PGPSignatureGenerator;
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator;
import org.bouncycastle.openpgp.PGPSignatureSubpacketVector;
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder;
import org.gnupg.GnuPGDummyKeyUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.JidTestUtil;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.EncryptionPurpose;
import org.pgpainless.algorithm.KeyFlag;
import org.pgpainless.encryption_signing.EncryptionResult;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.generation.KeySpec;
import org.pgpainless.key.generation.type.KeyType;
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve;
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.key.modification.secretkeyring.SecretKeyRingEditorInterface;
import org.pgpainless.key.protection.SecretKeyRingProtector;
import org.pgpainless.key.util.KeyRingUtils;
import org.pgpainless.signature.subpackets.SignatureSubpacketsUtil;
import org.pgpainless.util.Passphrase;

/**
 * Tests that a new version of a known key takes effect.
 */
@SuppressWarnings("JavaUtilDate")
public class KeyUpdateTest extends SmackTestSuite {

    private static final BareJid ALICE = JidTestUtil.BARE_JID_1;
    private static final BareJid BOB = JidTestUtil.BARE_JID_2;

    private static final SecretKeyRingProtector UNPROTECTED = SecretKeyRingProtector.unprotectedKeys();

    // The version of a key with the later signature is the newer one, but the time of a signature is only in seconds.
    private static final Date UPDATE = new Date(System.currentTimeMillis() + 60 * 1000);
    private static final Date AFTER_UPDATE = new Date(UPDATE.getTime() + 60 * 1000);

    private static final Date NEW_EXPIRATION = new Date(4102444800000L); // 2100-01-01

    @TempDir
    private Path directory;

    private OpenPgpStore store;
    private PGPSecretKeyRing key;
    private OpenPgpV4Fingerprint fingerprint;

    @BeforeEach
    public void setUp() throws Exception {
        store = new FileBasedOpenPgpStore(directory.resolve("alice").toFile());
        key = store.generateKeyRing(ALICE);
        fingerprint = new OpenPgpV4Fingerprint(key);
    }

    @Test
    public void newVersionOfPublicKeyIsUsedTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        PGPPublicKeyRing newCertificate = withNewExpiration(key).toCertificate();

        store.importPublicKey(ALICE, certificate);
        store.importPublicKey(ALICE, newCertificate);
        assertArrayEquals(newCertificate.getEncoded(), store.getPublicKeyRing(ALICE, fingerprint).getEncoded());

        // For example, because a server sends an outdated version.
        store.importPublicKey(ALICE, certificate);

        // The second store has to read the key from the file.
        for (OpenPgpStore store : new OpenPgpStore[] { store, new FileBasedOpenPgpStore(directory.resolve("alice").toFile()) }) {
            assertEquals(1, store.getPublicKeysOf(ALICE).size());
            KeyRingInfo info = new KeyRingInfo(store.getPublicKeyRing(ALICE, fingerprint), AFTER_UPDATE);
            assertEquals(NEW_EXPIRATION, info.getPrimaryKeyExpirationDate());
        }
    }

    /**
     * Everyone is able to manipulate a key, for example the server of the contact.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void revocationCanNotBeUndoneTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        PGPPublicKeyRing revokedCertificate = modify(key, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing().toCertificate();
        PGPPublicKeyRing manipulatedCertificate = withUnhashedSubpackets(revokedCertificate,
                PGPSignature.KEY_REVOCATION, new IssuerKeyID(false, 0x1234567890abcdefL));

        store.importPublicKey(ALICE, certificate);
        // This must neither have an effect, nor prevent that the correct revocation has one.
        store.importPublicKey(ALICE, manipulatedCertificate);
        assertArrayEquals(certificate.getEncoded(), store.getPublicKeyRing(ALICE, fingerprint).getEncoded());

        for (PGPPublicKeyRing version : Arrays.asList(revokedCertificate, certificate, manipulatedCertificate)) {
            store.importPublicKey(ALICE, version);
            PGPPublicKeyRing storedCertificate = store.getPublicKeyRing(ALICE, fingerprint);
            assertArrayEquals(revokedCertificate.getEncoded(), storedCertificate.getEncoded());
            assertFalse(new KeyRingInfo(storedCertificate).isUsableForEncryption(EncryptionPurpose.COMMUNICATIONS));
        }
    }

    /**
     * The revocation has to have an effect, no matter which manipulated versions of the key were imported before.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void manipulatedRevocationDoesNotPreventCorrectOneTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        long keyId = certificate.getPublicKey().getKeyID();
        SignatureSubpacket issuer = new IssuerKeyID(false, keyId);
        SignatureSubpacket wrongIssuer = new IssuerKeyID(false, 0x1234567890abcdefL);

        // The issuer is only in the unhashed subpackets, as in revocations created by older versions of GnuPG.
        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, new Date());
        PGPSignature revocation = createSignature(PGPSignature.KEY_REVOCATION, subpackets, issuer)
                .generateCertification(certificate.getPublicKey());
        PGPPublicKeyRing revokedCertificate = PGPPublicKeyRing.insertPublicKey(certificate,
                PGPPublicKey.addCertification(certificate.getPublicKey(), revocation));

        assertTrue(isMessageVerified(certificate));
        assertFalse(isMessageVerified(certificate, revokedCertificate));

        SignatureSubpacket[][] manipulations = {
                { }, { wrongIssuer }, { issuer, wrongIssuer }, { wrongIssuer, issuer },
        };
        for (SignatureSubpacket[] manipulation : manipulations) {
            PGPPublicKeyRing manipulatedCertificate = withUnhashedSubpackets(revokedCertificate,
                    PGPSignature.KEY_REVOCATION, manipulation);
            assertFalse(isMessageVerified(certificate, manipulatedCertificate, revokedCertificate));
            assertFalse(isMessageVerified(manipulatedCertificate, revokedCertificate));
        }
    }

    /**
     * A subkey that is used to sign has to be bound in both directions. The signature of the subkey may be in the unhashed
     * subpackets, where GnuPG puts it.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void manipulatedSubkeyDoesNotPreventCorrectOneTest() throws Exception {
        PGPPublicKeyRing originalCertificate = key.toCertificate();
        PGPPublicKey subkey = originalCertificate.getPublicKey(
                new KeyRingInfo(key).getSigningSubkeys().get(0).getKeyIdentifier());
        PGPSignature embeddedSignature = SignatureSubpacketsUtil.getEmbeddedSignature(subkey.getSignatures().next()).get(0);
        SignatureSubpacket issuer = new IssuerKeyID(false, originalCertificate.getPublicKey().getKeyID());

        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, new Date());
        subpackets.setKeyFlags(false, KeyFlags.SIGN_DATA);
        PGPSignature binding = createSignature(PGPSignature.SUBKEY_BINDING, subpackets, issuer,
                toSubpacket(embeddedSignature))
                .generateCertification(originalCertificate.getPublicKey(), subkey);

        PGPPublicKeyRing oldCertificate = PGPPublicKeyRing.removePublicKey(originalCertificate, subkey);
        PGPPublicKeyRing certificate = PGPPublicKeyRing.insertPublicKey(oldCertificate, PGPPublicKey.addCertification(
                new PGPPublicKey(subkey.getPublicKeyPacket(), new BcKeyFingerprintCalculator()), binding));
        assertFalse(isMessageVerified(oldCertificate));
        assertTrue(isMessageVerified(certificate));

        PGPSecretKey signingKey = key.getSecretKey(subkey.getKeyID());
        PGPSignatureGenerator generator = new PGPSignatureGenerator(new BcPGPContentSignerBuilder(
                subkey.getAlgorithm(), HashAlgorithmTags.SHA1), subkey);
        generator.init(PGPSignature.PRIMARYKEY_BINDING, signingKey.extractPrivateKey(null));
        PGPSignature weakSignature = generator.generateCertification(originalCertificate.getPublicKey(), subkey);

        SignatureSubpacket[][] manipulations = {
                { issuer },
                // This is a valid signature, but does not bind the subkey.
                { issuer, toSubpacket(binding) },
                // This one does, but is not accepted because of its hash algorithm.
                { issuer, toSubpacket(weakSignature) },
                { issuer, toSubpacket(embeddedSignature), toSubpacket(embeddedSignature) },
                { issuer, toSubpacket(embeddedSignature), new EmbeddedSignature(false, false, new byte[] { 4 }) },
        };
        for (SignatureSubpacket[] manipulation : manipulations) {
            PGPPublicKeyRing manipulatedCertificate = withUnhashedSubpackets(certificate, PGPSignature.SUBKEY_BINDING,
                    manipulation);
            assertTrue(isMessageVerified(oldCertificate, manipulatedCertificate, certificate));
            assertTrue(isMessageVerified(manipulatedCertificate, certificate));
        }

        // The signature of the subkey can also be in the hashed subpackets, where PGPainless puts it.
        PGPPublicKeyRing manipulatedCertificate = withUnhashedSubpackets(originalCertificate, PGPSignature.SUBKEY_BINDING,
                issuer, new EmbeddedSignature(false, false, new byte[] { 4 }));
        assertTrue(isMessageVerified(oldCertificate, manipulatedCertificate, originalCertificate));
        assertTrue(isMessageVerified(manipulatedCertificate, originalCertificate));
    }

    /**
     * The first version of a key could be manipulated too. As nothing of it is ever removed, this would have a permanent
     * effect.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void firstVersionOnlyContainsWhatIsSignedByTheKeyTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        PGPPublicKey primaryKey = certificate.getPublicKey();
        PGPPublicKey subkey = certificate.getPublicKey(new KeyRingInfo(key).getSigningSubkeys().get(0).getKeyIdentifier());

        PublicSubkeyPacket copyOfPrimaryKey = new PublicSubkeyPacket(primaryKey.getVersion(), primaryKey.getAlgorithm(),
                primaryKey.getCreationTime(), primaryKey.getPublicKeyPacket().getKey());
        PGPSecretKey otherKey = store.generateKeyRing(BOB).getSecretKey();
        PGPSignatureGenerator generator = new PGPSignatureGenerator(new BcPGPContentSignerBuilder(
                otherKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA512), otherKey.getPublicKey());
        generator.init(PGPSignature.DIRECT_KEY, otherKey.extractPrivateKey(null));
        PGPPublicKey signedPrimaryKey = PGPPublicKey.addCertification(primaryKey, generator.generateCertification(primaryKey));

        byte[][] manipulatedVersions = {
                org.bouncycastle.util.Arrays.concatenate(certificate.getEncoded(), copyOfPrimaryKey.getEncoded()),
                org.bouncycastle.util.Arrays.concatenate(certificate.getEncoded(), new PGPPublicKey(subkey.getPublicKeyPacket(),
                        new BcKeyFingerprintCalculator()).getEncoded()),
                PGPPublicKeyRing.insertPublicKey(certificate, signedPrimaryKey).getEncoded(),
        };
        for (byte[] manipulatedVersion : manipulatedVersions) {
            store.importPublicKey(ALICE, new PGPPublicKeyRing(manipulatedVersion, new BcKeyFingerprintCalculator()));
            assertArrayEquals(certificate.getEncoded(), store.getPublicKeyRing(ALICE, fingerprint).getEncoded());
            store.deletePublicKeyRing(ALICE, fingerprint);
        }
    }

    private static SignatureSubpacket toSubpacket(PGPSignature embeddedSignature) throws IOException {
        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.addEmbeddedSignature(false, embeddedSignature);
        return subpackets.generate().getSubpacket(SignatureSubpacketTags.EMBEDDED_SIGNATURE);
    }

    private PGPSignatureGenerator createSignature(int type, PGPSignatureSubpacketGenerator hashedSubpackets,
                    SignatureSubpacket... unhashedSubpackets) throws PGPException {
        PGPSecretKey primaryKey = key.getSecretKey();
        PGPSignatureGenerator generator = new PGPSignatureGenerator(new BcPGPContentSignerBuilder(
                primaryKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA512), primaryKey.getPublicKey());
        generator.init(type, primaryKey.extractPrivateKey(null));
        generator.setHashedSubpackets(hashedSubpackets.generate());
        generator.setUnhashedSubpackets(PGPSignatureSubpacketVector.fromSubpackets(unhashedSubpackets));
        return generator;
    }

    /**
     * Check if Bob considers a message of Alice to be signed by Alice.
     *
     * @param versions the versions of Alice's key that Bob gets one after the other.
     * @return <code>true</code> if the message is verified.
     * @throws Exception if an exception occurs.
     */
    private boolean isMessageVerified(PGPPublicKeyRing... versions) throws Exception {
        Path directory = Files.createTempDirectory(this.directory, "bob");
        OpenPgpStore bobStore = new FileBasedOpenPgpStore(directory.toFile());
        PGPSecretKeyRing bobKey = bobStore.generateKeyRing(BOB);
        bobStore.importSecretKey(BOB, bobKey);
        for (PGPPublicKeyRing version : versions) {
            bobStore.importPublicKey(ALICE, version);
        }
        bobStore.setAnnouncedFingerprintsOf(ALICE, Collections.singletonMap(fingerprint, new Date()));

        store.importSecretKey(ALICE, key);
        importAndTrust(store, ALICE, key);
        importAndTrust(store, BOB, bobKey);

        OpenPgpContact alice = new OpenPgpContact(ALICE, bobStore) {
            @Override
            public void updateKeys(XMPPConnection connection) {
                // There is no newer version.
            }
        };
        OpenPgpMessage message = new PainlessOpenPgpProvider(bobStore).decryptAndOrVerify(null,
                encryptForBob().getElement(), new OpenPgpSelf(BOB, bobStore), alice);
        return message.getMetadata().isVerifiedSigned();
    }

    /**
     * Replace the unhashed subpackets of signatures. They are not protected by the signature.
     *
     * @param certificate the certificate that contains the signatures.
     * @param signatureType the type of the signatures to change.
     * @param unhashedSubpackets the new unhashed subpackets.
     * @return the manipulated certificate.
     * @throws IOException if an I/O error occurs.
     */
    private static PGPPublicKeyRing withUnhashedSubpackets(PGPPublicKeyRing certificate, int signatureType,
                    SignatureSubpacket... unhashedSubpackets) throws IOException {
        BCPGInputStream input = new BCPGInputStream(new ByteArrayInputStream(certificate.getEncoded()));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        BCPGOutputStream packetOutput = new BCPGOutputStream(output, PacketFormat.CURRENT);
        for (Packet packet = input.readPacket(); packet != null; packet = input.readPacket()) {
            if (packet instanceof SignaturePacket && ((SignaturePacket) packet).getSignatureType() == signatureType) {
                SignaturePacket signature = (SignaturePacket) packet;
                packet = new SignaturePacket(signature.getVersion(), signature.getSignatureType(), signature.getKeyID(),
                        signature.getKeyAlgorithm(), signature.getHashAlgorithm(), signature.getHashedSubPackets(),
                        unhashedSubpackets, signature.getFingerPrint(), signature.getSignature());
            }
            ((ContainedPacket) packet).encode(packetOutput);
        }
        packetOutput.close();
        return new PGPPublicKeyRing(output.toByteArray(), new BcKeyFingerprintCalculator());
    }

    /**
     * Otherwise a server could make the stored key grow without a limit, or unusable.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void onlyChangesSignedByTheKeyAreUsedTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        PGPPublicKeyRing otherCertificate = store.generateKeyRing(ALICE).toCertificate();
        Iterator<PGPPublicKey> otherKeys = otherCertificate.iterator();
        PGPPublicKey otherPrimaryKey = otherKeys.next();
        PGPSignature otherSignature = otherPrimaryKey.getSignaturesForID("xmpp:" + ALICE).next();

        PGPPublicKey primaryKey = certificate.getPublicKey();
        primaryKey = PGPPublicKey.addCertification(primaryKey, "xmpp:" + ALICE, otherSignature);
        primaryKey = PGPPublicKey.addCertification(primaryKey, "xmpp:" + BOB, otherSignature);
        // The signature is one of the key, but for another User ID.
        primaryKey = PGPPublicKey.addCertification(primaryKey, "Alice", primaryKey.getSignaturesForID("xmpp:" + ALICE).next());
        PGPPublicKeyRing manipulatedCertificate = PGPPublicKeyRing.insertPublicKey(certificate, primaryKey);
        manipulatedCertificate = PGPPublicKeyRing.insertPublicKey(manipulatedCertificate, otherKeys.next());

        store.importPublicKey(ALICE, certificate);
        store.importPublicKey(ALICE, manipulatedCertificate);
        assertArrayEquals(certificate.getEncoded(), store.getPublicKeyRing(ALICE, fingerprint).getEncoded());
    }

    @Test
    public void newVersionOfSecretKeyIsUsedTest() throws Exception {
        PGPSecretKeyRing newKey = withNewExpiration(key);
        PGPSecretKeyRing newKeyWithPassphrase = modify(newKey, new Date())
                .changePassphraseFromOldPassphrase(Passphrase.emptyPassphrase())
                .withSecureDefaultSettings()
                .toNewPassphrase(Passphrase.fromPassword("secret"))
                .done().getPGPSecretKeyRing();

        store.importSecretKey(ALICE, key);
        // The new version may as well be an old backup with another passphrase.
        store.importSecretKey(ALICE, newKeyWithPassphrase);

        assertEquals(1, store.getSecretKeysOf(ALICE).size());
        assertArrayEquals(newKey.getEncoded(), store.getSecretKeyRing(ALICE, fingerprint).getEncoded());
    }

    /**
     * The secret part of a key is missing, for example, if it is kept offline or on a smart card.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void secretPartOfKeyIsNotLostTest() throws Exception {
        KeyIdentifier signingKey = new KeyRingInfo(key).getSigningSubkeys().get(0).getKeyIdentifier();
        PGPSecretKeyRing keyWithoutSigningKey = KeyRingUtils.stripSecretKey(key, signingKey);
        PGPSecretKeyRing keyWithoutPrimaryKey = GnuPGDummyKeyUtil.modify(key)
                .removePrivateKeys(GnuPGDummyKeyUtil.KeyFilter.only(key.getSecretKey().getKeyIdentifier()));
        PGPSecretKeyRing keyOnSmartCard = GnuPGDummyKeyUtil.modify(key)
                .divertPrivateKeysToCard(GnuPGDummyKeyUtil.KeyFilter.any());
        assertNull(keyWithoutSigningKey.getSecretKey(signingKey));
        assertTrue(keyWithoutPrimaryKey.getSecretKey().isPrivateKeyEmpty());
        assertFalse(keyOnSmartCard.getSecretKey().isPrivateKeyEmpty());

        for (PGPSecretKeyRing incompleteKey : Arrays.asList(keyWithoutSigningKey, keyWithoutPrimaryKey, keyOnSmartCard)) {
            // The order of the imports must not matter.
            for (boolean isIncompleteKeyFirst : new boolean[] { false, true }) {
                store.importSecretKey(ALICE, isIncompleteKeyFirst ? incompleteKey : key);
                store.importSecretKey(ALICE, isIncompleteKeyFirst ? key : incompleteKey);

                assertEquals(1, store.getSecretKeysOf(ALICE).size());
                PGPSecretKeyRing storedKey = store.getSecretKeyRing(ALICE, fingerprint);
                assertArrayEquals(key.getEncoded(), storedKey.getEncoded());
                store.deleteSecretKeyRing(ALICE, fingerprint);
            }
        }
    }

    /**
     * PGPainless uses all signing keys by default.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void signingKeyWithoutSecretPartIsNotUsedTest() throws Exception {
        // By default, PGPainless uses the present time, which may already be the next second after the one of the
        // signature that binds the subkey. The subkey would then not be valid.
        KeySpec keySpec = KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA)
                .setKeyCreationDate(key.getPublicKey().getCreationTime()).build();
        PGPSecretKeyRing newKey = modify(key, new Date())
                .addSubKey(keySpec, Passphrase.emptyPassphrase(), UNPROTECTED).done().getPGPSecretKeyRing();
        List<OpenPGPComponentKey> signingKeys = new KeyRingInfo(newKey).getSigningSubkeys();
        assertEquals(2, signingKeys.size());

        importAndTrust(store, BOB, store.generateKeyRing(BOB));
        for (OpenPGPComponentKey signingKey : signingKeys) {
            KeyIdentifier keyId = signingKey.getKeyIdentifier();
            PGPSecretKeyRing keyOnSmartCard = GnuPGDummyKeyUtil.modify(newKey)
                    .divertPrivateKeysToCard(GnuPGDummyKeyUtil.KeyFilter.only(keyId));
            PGPSecretKeyRing strippedKey = KeyRingUtils.stripSecretKey(newKey, keyId);
            for (PGPSecretKeyRing incompleteKey : Arrays.asList(keyOnSmartCard, strippedKey)) {
                store.importSecretKey(ALICE, incompleteKey);
                importAndTrust(store, ALICE, incompleteKey);

                assertEquals(1, OpenPgpKeyUtil.getUsableSigningKeys(incompleteKey).size());
                assertNotNull(encryptForBob());
                store.deleteSecretKeyRing(ALICE, fingerprint);
            }
        }
    }

    @Test
    public void unusableKeyIsNotUsedToSignTest() throws Exception {
        PGPSecretKeyRing otherKey;
        do {
            // The newest key is preferred, but the creation time is only in seconds.
            otherKey = store.generateKeyRing(ALICE);
        } while (otherKey.getPublicKey().getCreationTime().getTime() == key.getPublicKey().getCreationTime().getTime());
        store.importSecretKey(ALICE, key);
        store.importSecretKey(ALICE, otherKey);

        OpenPgpSelf self = new OpenPgpSelf(ALICE, store);
        OpenPgpV4Fingerprint preferredFingerprint = self.getSigningKeyFingerprint();
        PGPSecretKeyRing preferredKey = preferredFingerprint.equals(fingerprint) ? key : otherKey;

        Date expiration = new Date(System.currentTimeMillis() + 1000);
        PGPSecretKeyRing expiredKey = modify(preferredKey, new Date()).setExpirationDate(expiration, UNPROTECTED).done().getPGPSecretKeyRing();
        Thread.sleep(1000);
        PGPSecretKeyRing revokedKey = modify(preferredKey, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing();

        PGPSecretKeyRing keyWithoutUserId = modify(preferredKey, new Date())
                .revokeUserId("xmpp:" + ALICE, UNPROTECTED).done().getPGPSecretKeyRing();

        for (PGPSecretKeyRing unusableKey : Arrays.asList(expiredKey, revokedKey, keyWithoutUserId)) {
            store.deleteSecretKeyRing(ALICE, preferredFingerprint);
            // A key without a User ID of its owner can not be imported, but it can be revoked later.
            store.importSecretKey(ALICE, preferredKey);
            store.importSecretKey(ALICE, unusableKey);
            assertEquals(2, store.getSecretKeysOf(ALICE).size());
            assertNotEquals(preferredFingerprint, self.getSigningKeyFingerprint());
        }
    }

    /**
     * If another client of the user changes the own key, then only its public part is published.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void newVersionOfOwnPublicKeyIsUsedToSignTest() throws Exception {
        OpenPgpSelf self = new OpenPgpSelf(ALICE, store);
        store.importSecretKey(ALICE, key);
        store.importPublicKey(ALICE, key.toCertificate());
        assertFalse(OpenPgpKeyUtil.getUsableSigningKeys(self.getSigningKeyRing()).isEmpty());

        PGPSecretKeyRing revokedKey = modify(key, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        store.importPublicKey(ALICE, revokedKey.toCertificate());
        assertTrue(OpenPgpKeyUtil.getUsableSigningKeys(self.getSigningKeyRing()).isEmpty());
        // The secret part of the key must not be lost.
        assertArrayEquals(revokedKey.getEncoded(), store.getSecretKeyRing(ALICE, fingerprint).getEncoded());
    }

    /**
     * For example, to be able to read old messages with a backup of the key.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void expiredOrRevokedKeyBelongsToOwnerTest() throws Exception {
        Date expiration = new Date(System.currentTimeMillis() + 1000);
        PGPSecretKeyRing expiredKey = modify(key, new Date()).setExpirationDate(expiration, UNPROTECTED).done().getPGPSecretKeyRing();
        PGPSecretKeyRing revokedKey = modify(key, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        Thread.sleep(1000);

        for (PGPSecretKeyRing unusableKey : Arrays.asList(expiredKey, revokedKey)) {
            assertThrows(MissingUserIdOnKeyException.class, () -> store.importSecretKey(BOB, unusableKey));
            store.importSecretKey(ALICE, unusableKey);
            store.importPublicKey(ALICE, unusableKey.toCertificate());
            store.setAnnouncedFingerprintsOf(ALICE, Collections.singletonMap(fingerprint, new Date()));

            assertEquals(1, store.getOpenPgpContact(ALICE).getAnnouncedPublicKeys().size());
            store.deleteSecretKeyRing(ALICE, fingerprint);
            store.deletePublicKeyRing(ALICE, fingerprint);
        }
    }

    /**
     * The User ID is used to ensure that the key belongs to the contact.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void revocationOfUserIdIsUsedTest() throws Exception {
        PGPSecretKeyRing keyWithOtherUserId = modify(key, new Date()).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();
        PGPSecretKeyRing keyWithRevokedUserId = modify(keyWithOtherUserId, UPDATE)
                .revokeUserId("xmpp:" + ALICE, UNPROTECTED).done().getPGPSecretKeyRing();

        store.importPublicKey(ALICE, key.toCertificate());
        store.importPublicKey(ALICE, keyWithRevokedUserId.toCertificate());

        KeyRingInfo info = new KeyRingInfo(store.getPublicKeyRing(ALICE, fingerprint), AFTER_UPDATE);
        assertFalse(info.isUserIdValid("xmpp:" + ALICE));
    }

    /**
     * The User ID may as well be revoked with a key that is no longer announced. PGPainless only considers the User ID of a
     * key if it is asked to do so.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void keyWithRevokedUserIdIsNotUsedToVerifyTest() throws Exception {
        PGPSecretKeyRing keyWithOtherUserId = modify(key, new Date()).addUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();
        PGPSecretKeyRing keyWithRevokedUserId = modify(keyWithOtherUserId, new Date())
                .revokeUserId("xmpp:" + ALICE, UNPROTECTED).done().getPGPSecretKeyRing();
        PGPSecretKeyRing keyWithOtherRevokedUserId = modify(keyWithOtherUserId, new Date())
                .revokeUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();

        assertTrue(isMessageVerified(keyWithOtherUserId.toCertificate()));
        assertFalse(isMessageVerified(keyWithOtherUserId.toCertificate(), keyWithRevokedUserId.toCertificate()));
        assertTrue(isMessageVerified(keyWithOtherUserId.toCertificate(), keyWithOtherRevokedUserId.toCertificate()));
    }

    /**
     * PGPainless considers all User IDs of a key to be invalid if the primary one is invalid.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void revocationOfOtherUserIdHasNoEffectTest() throws Exception {
        PGPSecretKeyRing keyWithOtherUserId = PGPainless.getInstance().buildKey()
                .setPrimaryKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.CERTIFY_OTHER, KeyFlag.SIGN_DATA))
                .addSubkey(KeySpec.getBuilder(KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS))
                .addUserId("Alice")
                .addUserId("xmpp:" + ALICE)
                .build().getPGPSecretKeyRing();
        PGPSecretKeyRing keyWithRevokedUserId = modify(keyWithOtherUserId, new Date())
                .revokeUserId("Alice", UNPROTECTED).done().getPGPSecretKeyRing();

        importAndTrust(store, BOB, store.generateKeyRing(BOB));
        for (PGPSecretKeyRing version : Arrays.asList(keyWithOtherUserId, keyWithRevokedUserId)) {
            store.importSecretKey(ALICE, version);
            importAndTrust(store, ALICE, version);

            assertEquals(1, store.getOpenPgpContact(ALICE).getTrustedAnnouncedKeys().size());
            assertNotNull(encryptForBob());
            List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
            assertNotNull(new PainlessOpenPgpProvider(store).sign(new SignElement(Collections.singleton(BOB), new Date(),
                    payload), new OpenPgpSelf(ALICE, store)));
        }
    }

    /**
     * If a contact has multiple devices, then a single revoked key must not prevent sending messages.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void messageIsNotEncryptedToRevokedKeyTest() throws Exception {
        PGPSecretKeyRing bobKey = store.generateKeyRing(BOB);
        PGPSecretKeyRing secondBobKey = store.generateKeyRing(BOB);
        store.importSecretKey(ALICE, key);
        importAndTrust(store, ALICE, key);
        importAndTrust(store, BOB, bobKey, secondBobKey);

        PGPSecretKeyRing revokedKey = modify(secondBobKey, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        store.importPublicKey(BOB, revokedKey.toCertificate());

        OpenPgpElementAndMetadata message = encryptForBob();
        assertTrue(message.getMetadata().isEncryptedFor(bobKey.toCertificate()));
        assertFalse(message.getMetadata().isEncryptedFor(secondBobKey.toCertificate()));

        revokedKey = modify(bobKey, new Date()).revoke(UNPROTECTED).done().getPGPSecretKeyRing();
        store.importPublicKey(BOB, revokedKey.toCertificate());
        assertThrows(PGPException.class, this::encryptForBob);
    }

    /**
     * PGPainless throws if a key prefers an algorithm that it does not know.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unknownPreferredAlgorithmIsIgnoredTest() throws Exception {
        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, new Date());
        subpackets.setKeyFlags(false, KeyFlags.ENCRYPT_COMMS);
        subpackets.setPreferredSymmetricAlgorithms(false, new int[] { 100, SymmetricKeyAlgorithmTags.AES_192 });

        store.importSecretKey(ALICE, key);
        store.importPublicKey(ALICE, certificateWithEncryptionSubkey(subpackets));
        store.setAnnouncedFingerprintsOf(ALICE, Collections.singletonMap(fingerprint, new Date()));
        store.getOpenPgpContact(ALICE).trust(fingerprint);
        importAndTrust(store, BOB, store.generateKeyRing(BOB));

        EncryptionResult result = encryptForBob().getMetadata();
        assertEquals(MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithmTags.AES_192),
                result.getEncryptionMechanism());
    }

    /**
     * The own key may have been created by another application, or changed since the message was sent.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void messageToKeyWithoutKeyFlagsIsDecryptedTest() throws Exception {
        store.importSecretKey(ALICE, key);
        importAndTrust(store, ALICE, key);
        importAndTrust(store, BOB, store.generateKeyRing(BOB));
        OpenPgpElementAndMetadata message = encryptForBob();

        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, new Date());
        PGPPublicKeyRing certificate = certificateWithEncryptionSubkey(subpackets);
        store.deleteSecretKeyRing(ALICE, fingerprint);
        store.importSecretKey(ALICE, PGPSecretKeyRing.replacePublicKeys(key, certificate));

        OpenPgpMessage decrypted = new PainlessOpenPgpProvider(store).decryptAndOrVerify(null, message.getElement(),
                new OpenPgpSelf(ALICE, store), store.getOpenPgpContact(ALICE));
        assertTrue(decrypted.getMetadata().isVerifiedSigned());
    }

    /**
     * Keys of GnuPG neither have a direct key signature, nor a primary User ID unless the user selects one. Then Bouncy Castle
     * uses the oldest User ID, even if it is revoked.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void revocationOfOldestUserIdHasNoEffectTest() throws Exception {
        String mailUserId = "Alice <alice@example.org>";
        PGPPublicKey primaryKey = withUserId(new PGPPublicKey(key.getPublicKey().getPublicKeyPacket(),
                new BcKeyFingerprintCalculator()), mailUserId, PGPSignature.POSITIVE_CERTIFICATION);
        // The User IDs must have a different age, but the time of a signature is only in seconds.
        Thread.sleep(1000);
        primaryKey = withUserId(primaryKey, "xmpp:" + ALICE, PGPSignature.POSITIVE_CERTIFICATION);
        primaryKey = withUserId(primaryKey, mailUserId, PGPSignature.CERTIFICATION_REVOCATION);
        PGPPublicKeyRing certificate = PGPPublicKeyRing.insertPublicKey(key.toCertificate(), primaryKey);
        assertTrue(isMessageVerified(certificate));

        importAndTrust(store, ALICE, PGPSecretKeyRing.replacePublicKeys(key, certificate));
        importAndTrust(store, BOB, store.generateKeyRing(BOB));
        // This also encrypts to our own key.
        assertEquals(2, encryptForBob().getMetadata().getRecipients().size());
    }

    private PGPPublicKey withUserId(PGPPublicKey primaryKey, String userId, int signatureType) throws PGPException {
        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, new Date());
        if (signatureType == PGPSignature.CERTIFICATION_REVOCATION) {
            subpackets.setRevocationReason(false, RevocationReasonTags.USER_NO_LONGER_VALID, "");
        } else {
            subpackets.setKeyFlags(false, KeyFlags.CERTIFY_OTHER);
        }
        PGPSignature signature = createSignature(signatureType, subpackets, new IssuerKeyID(false, primaryKey.getKeyID()))
                .generateCertification(userId, primaryKey);
        return PGPPublicKey.addCertification(primaryKey, userId, signature);
    }

    /**
     * Bouncy Castle evaluates every combination of a signature on the primary key with a signature on a subkey.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void keyWithTooManySignaturesIsRefusedTest() throws Exception {
        PGPPublicKeyRing certificate = key.toCertificate();
        store.importPublicKey(ALICE, certificate);

        PGPPublicKey primaryKey = certificate.getPublicKey();
        PGPPublicKey subkey = certificate.getPublicKey(
                new KeyRingInfo(key).getEncryptionSubkeys(EncryptionPurpose.COMMUNICATIONS).get(0).getKeyIdentifier());
        SignatureSubpacket issuer = new IssuerKeyID(false, primaryKey.getKeyID());
        for (int i = 0; i < 40; i++) {
            PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
            subpackets.setSignatureCreationTime(false, new Date(System.currentTimeMillis() - i * 1000));
            primaryKey = PGPPublicKey.addCertification(primaryKey,
                    createSignature(PGPSignature.DIRECT_KEY, subpackets, issuer).generateCertification(primaryKey));
            subkey = PGPPublicKey.addCertification(subkey, createSignature(PGPSignature.SUBKEY_BINDING, subpackets, issuer)
                    .generateCertification(primaryKey, subkey));
        }
        PGPPublicKeyRing newCertificate = PGPPublicKeyRing.insertPublicKey(
                PGPPublicKeyRing.insertPublicKey(certificate, primaryKey), subkey);

        assertThrows(IllegalArgumentException.class, () -> store.importPublicKey(ALICE, newCertificate));
        assertArrayEquals(certificate.getEncoded(), store.getPublicKeyRing(ALICE, fingerprint).getEncoded());
    }

    private PGPPublicKeyRing certificateWithEncryptionSubkey(PGPSignatureSubpacketGenerator hashedSubpackets)
            throws PGPException {
        PGPPublicKeyRing certificate = key.toCertificate();
        PGPPublicKey subkey = certificate.getPublicKey(
                new KeyRingInfo(key).getEncryptionSubkeys(EncryptionPurpose.COMMUNICATIONS).get(0).getKeyIdentifier());
        PGPSignature binding = createSignature(PGPSignature.SUBKEY_BINDING, hashedSubpackets,
                new IssuerKeyID(false, certificate.getPublicKey().getKeyID()))
                .generateCertification(certificate.getPublicKey(), subkey);
        return PGPPublicKeyRing.insertPublicKey(certificate, PGPPublicKey.addCertification(
                new PGPPublicKey(subkey.getPublicKeyPacket(), new BcKeyFingerprintCalculator()), binding));
    }

    private static SecretKeyRingEditorInterface modify(PGPSecretKeyRing key, Date referenceTime) {
        PGPainless api = PGPainless.getInstance();
        return api.modify(api.toKey(key), referenceTime);
    }

    private static PGPSecretKeyRing withNewExpiration(PGPSecretKeyRing key) throws PGPException {
        return modify(key, UPDATE).setExpirationDate(NEW_EXPIRATION, UNPROTECTED).done().getPGPSecretKeyRing();
    }

    private OpenPgpElementAndMetadata encryptForBob() throws Exception {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));
        return new PainlessOpenPgpProvider(store).signAndEncrypt(new SigncryptElement(Collections.singleton(BOB), payload),
                new OpenPgpSelf(ALICE, store), Collections.singleton(store.getOpenPgpContact(BOB)));
    }

    private static void importAndTrust(OpenPgpStore store, BareJid owner, PGPSecretKeyRing... keys) throws Exception {
        Map<OpenPgpV4Fingerprint, Date> announcedFingerprints = new HashMap<>();
        for (PGPSecretKeyRing key : keys) {
            OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(key);
            store.importPublicKey(owner, key.toCertificate());
            store.getOpenPgpContact(owner).trust(fingerprint);
            announcedFingerprints.put(fingerprint, new Date());
        }
        store.setAnnouncedFingerprintsOf(owner, announcedFingerprints);
    }
}
