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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.Date;
import java.util.Iterator;

import org.bouncycastle.bcpg.ArmoredOutputStream;
import org.bouncycastle.bcpg.CompressionAlgorithmTags;
import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags;
import org.bouncycastle.bcpg.PublicKeyPacket;
import org.bouncycastle.bcpg.PublicSubkeyPacket;
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags;
import org.bouncycastle.bcpg.sig.Features;
import org.bouncycastle.bcpg.sig.KeyFlags;
import org.bouncycastle.bcpg.sig.RevocationReasonTags;
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator;
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator;
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters;
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters;
import org.bouncycastle.openpgp.PGPCompressedDataGenerator;
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPKeyPair;
import org.bouncycastle.openpgp.PGPKeyRingGenerator;
import org.bouncycastle.openpgp.PGPLiteralData;
import org.bouncycastle.openpgp.PGPLiteralDataGenerator;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.PGPSignatureGenerator;
import org.bouncycastle.openpgp.PGPSignatureSubpacketGenerator;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider;
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair;
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator;
import org.jxmpp.jid.BareJid;

/**
 * Creates single OpenPGP packets, to assemble messages which PGPainless would not create.
 */
@SuppressWarnings("JavaUtilDate")
public final class OpenPgpPackets {

    private static final SecureRandom RANDOM = new SecureRandom();

    private OpenPgpPackets() {
    }

    public static byte[] concat(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part);
        }
        return out.toByteArray();
    }

    /**
     * Generate a key which signs with the primary key, and has a subkey for the encryption.
     *
     * @param owner the owner.
     * @param creation the time of creation.
     * @param lifetimeInSeconds the time until the key expires, or <code>0</code> if it does not expire.
     * @return the key.
     * @throws PGPException if the key can not be generated.
     */
    public static PGPSecretKeyRing generateKey(BareJid owner, Date creation, long lifetimeInSeconds) throws PGPException {
        return generateKey("xmpp:" + owner, creation, lifetimeInSeconds);
    }

    public static PGPSecretKeyRing generateKey(String userId, Date creation, long lifetimeInSeconds) throws PGPException {
        Ed25519KeyPairGenerator signingKeyGenerator = new Ed25519KeyPairGenerator();
        signingKeyGenerator.init(new Ed25519KeyGenerationParameters(RANDOM));
        PGPKeyPair signingKey = new BcPGPKeyPair(PublicKeyPacket.VERSION_4, PublicKeyAlgorithmTags.EDDSA_LEGACY,
                signingKeyGenerator.generateKeyPair(), creation);
        X25519KeyPairGenerator encryptionKeyGenerator = new X25519KeyPairGenerator();
        encryptionKeyGenerator.init(new X25519KeyGenerationParameters(RANDOM));
        PGPKeyPair encryptionKey = new BcPGPKeyPair(PublicKeyPacket.VERSION_4, PublicKeyAlgorithmTags.ECDH,
                encryptionKeyGenerator.generateKeyPair(), creation);

        PGPSignatureSubpacketGenerator primary = new PGPSignatureSubpacketGenerator();
        primary.setSignatureCreationTime(false, creation);
        primary.setKeyFlags(true, KeyFlags.CERTIFY_OTHER | KeyFlags.SIGN_DATA);
        primary.setPreferredSymmetricAlgorithms(false, new int[] { SymmetricKeyAlgorithmTags.AES_256 });
        primary.setPreferredHashAlgorithms(false, new int[] { HashAlgorithmTags.SHA512 });
        primary.setFeature(false, Features.FEATURE_MODIFICATION_DETECTION);
        PGPSignatureSubpacketGenerator subkey = new PGPSignatureSubpacketGenerator();
        subkey.setSignatureCreationTime(false, creation);
        subkey.setKeyFlags(true, KeyFlags.ENCRYPT_COMMS | KeyFlags.ENCRYPT_STORAGE);
        if (lifetimeInSeconds != 0) {
            primary.setKeyExpirationTime(true, lifetimeInSeconds);
            subkey.setKeyExpirationTime(true, lifetimeInSeconds);
        }

        PGPKeyRingGenerator generator = new PGPKeyRingGenerator(PGPSignature.POSITIVE_CERTIFICATION, signingKey,
                userId, new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1), primary.generate(), null,
                new BcPGPContentSignerBuilder(signingKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA512), null);
        generator.addSubKey(encryptionKey, subkey.generate(), null);
        return generator.generateSecretKeyRing();
    }

    /**
     * Certify a User ID, which may be a new one.
     *
     * @param certificate the current version of the key.
     * @param key the secret key.
     * @param userId the User ID.
     * @param creation the creation time of the certification.
     * @param lifetimeInSeconds the time between the creation of the key and its expiration, or <code>0</code>.
     * @return the new version of the key.
     * @throws PGPException if the certification can not be created.
     */
    public static PGPPublicKeyRing certify(PGPPublicKeyRing certificate, PGPSecretKeyRing key, String userId, Date creation,
            long lifetimeInSeconds) throws PGPException {
        return certify(certificate, key, userId, creation, lifetimeInSeconds, 0);
    }

    public static PGPPublicKeyRing certify(PGPPublicKeyRing certificate, PGPSecretKeyRing key, String userId, Date creation,
            long lifetimeInSeconds, long signatureLifetimeInSeconds) throws PGPException {
        PGPSignatureSubpacketGenerator subpackets = signatureSubpackets(key, creation);
        subpackets.setKeyFlags(true, KeyFlags.CERTIFY_OTHER | KeyFlags.SIGN_DATA);
        if (lifetimeInSeconds != 0) {
            subpackets.setKeyExpirationTime(true, lifetimeInSeconds);
        }
        if (signatureLifetimeInSeconds != 0) {
            subpackets.setSignatureExpirationTime(true, signatureLifetimeInSeconds);
        }
        return addUserIdSignature(certificate, userId,
                signatureGenerator(key, PGPSignature.POSITIVE_CERTIFICATION, subpackets));
    }

    /**
     * Revoke a User ID because it is no longer valid.
     *
     * @param certificate the current version of the key.
     * @param key the secret key.
     * @param userId the User ID.
     * @param creation the creation time of the revocation.
     * @return the new version of the key.
     * @throws PGPException if the revocation can not be created.
     */
    public static PGPPublicKeyRing revokeUserId(PGPPublicKeyRing certificate, PGPSecretKeyRing key, String userId,
            Date creation) throws PGPException {
        PGPSignatureSubpacketGenerator subpackets = signatureSubpackets(key, creation);
        subpackets.setRevocationReason(false, RevocationReasonTags.USER_NO_LONGER_VALID, "");
        return addUserIdSignature(certificate, userId,
                signatureGenerator(key, PGPSignature.CERTIFICATION_REVOCATION, subpackets));
    }

    private static PGPPublicKeyRing addUserIdSignature(PGPPublicKeyRing certificate, String userId,
            PGPSignatureGenerator generator) throws PGPException {
        PGPPublicKey primaryKey = certificate.getPublicKey();
        return PGPPublicKeyRing.insertPublicKey(certificate, PGPPublicKey.addCertification(primaryKey, userId,
                generator.generateCertification(userId, primaryKey)));
    }

    /**
     * Add a direct-key signature.
     *
     * @param certificate the current version of the key.
     * @param key the secret key.
     * @param creation the creation time of the signature.
     * @param lifetimeInSeconds the time between the creation of the key and its expiration, or <code>0</code>.
     * @return the new version of the key.
     * @throws PGPException if the signature can not be created.
     */
    public static PGPPublicKeyRing addDirectKeySignature(PGPPublicKeyRing certificate, PGPSecretKeyRing key, Date creation,
            long lifetimeInSeconds) throws PGPException {
        return addDirectKeySignature(certificate, key, creation, lifetimeInSeconds, 0);
    }

    /**
     * Add a direct-key signature that expires itself.
     *
     * @param certificate the current version of the key.
     * @param key the secret key.
     * @param creation the creation time of the signature.
     * @param lifetimeInSeconds the time between the creation of the key and its expiration, or <code>0</code>.
     * @param signatureLifetimeInSeconds the time until the signature expires, or <code>0</code>.
     * @return the new version of the key.
     * @throws PGPException if the signature can not be created.
     */
    public static PGPPublicKeyRing addDirectKeySignature(PGPPublicKeyRing certificate, PGPSecretKeyRing key, Date creation,
            long lifetimeInSeconds, long signatureLifetimeInSeconds) throws PGPException {
        PGPSignatureSubpacketGenerator subpackets = signatureSubpackets(key, creation);
        subpackets.setKeyFlags(true, KeyFlags.CERTIFY_OTHER | KeyFlags.SIGN_DATA);
        if (signatureLifetimeInSeconds != 0) {
            subpackets.setSignatureExpirationTime(true, signatureLifetimeInSeconds);
        }
        if (lifetimeInSeconds != 0) {
            subpackets.setKeyExpirationTime(true, lifetimeInSeconds);
        }
        PGPPublicKey primaryKey = certificate.getPublicKey();
        PGPSignature signature = signatureGenerator(key, PGPSignature.DIRECT_KEY, subpackets)
                .generateCertification(primaryKey);
        return PGPPublicKeyRing.insertPublicKey(certificate, PGPPublicKey.addCertification(primaryKey, signature));
    }

    /**
     * Add the public key of someone else as a subkey, which does not require a signature of that key.
     *
     * @param certificate the current version of the key.
     * @param key the secret key.
     * @param foreignKey the key to add.
     * @param creation the creation time of the binding signature.
     * @param keyFlags the values of the key flags subpackets of the binding signature, usually at most one.
     * @return the new version of the key.
     * @throws PGPException if the subkey can not be added.
     */
    public static PGPPublicKeyRing addForeignSubkey(PGPPublicKeyRing certificate, PGPSecretKeyRing key,
            PGPPublicKey foreignKey, Date creation, int... keyFlags) throws PGPException {
        PGPPublicKey subkey = certificate.getPublicKey(foreignKey.getKeyID());
        if (subkey == null) {
            PublicKeyPacket packet = foreignKey.getPublicKeyPacket();
            subkey = new PGPPublicKey(new PublicSubkeyPacket(packet.getVersion(), packet.getAlgorithm(), packet.getTime(),
                    packet.getKey()), new BcKeyFingerprintCalculator());
        }
        PGPSignatureSubpacketGenerator subpackets = signatureSubpackets(key, creation);
        for (int flags : keyFlags) {
            subpackets.addCustomSubpacket(new KeyFlags(true, flags));
        }
        PGPSignature binding = signatureGenerator(key, PGPSignature.SUBKEY_BINDING, subpackets)
                .generateCertification(certificate.getPublicKey(), subkey);
        return PGPPublicKeyRing.insertPublicKey(certificate, PGPPublicKey.addCertification(subkey, binding));
    }

    public static byte[] signature(PGPSecretKeyRing signer, byte[] data, Date creation) throws IOException, PGPException {
        PGPSignatureGenerator generator = signatureGenerator(signer, PGPSignature.BINARY_DOCUMENT, creation);
        generator.update(data);
        return generator.generate().getEncoded();
    }

    /**
     * Create the packet which announces a signature that follows after the signed data.
     *
     * @param signer the signer.
     * @param isNested <code>true</code> if the next packet is not a one-pass signature for the same data.
     * @return the packet.
     * @throws IOException if the packet can not be encoded.
     * @throws PGPException if the packet can not be created.
     */
    public static byte[] onePassSignature(PGPSecretKeyRing signer, boolean isNested) throws IOException, PGPException {
        return signatureGenerator(signer, PGPSignature.BINARY_DOCUMENT, new Date()).generateOnePassVersion(isNested)
                .getEncoded();
    }

    private static PGPSignatureGenerator signatureGenerator(PGPSecretKeyRing signer, int type, Date creation)
            throws PGPException {
        return signatureGenerator(signer, type, signatureSubpackets(signer, creation));
    }

    private static PGPSignatureSubpacketGenerator signatureSubpackets(PGPSecretKeyRing signer, Date creation) {
        PGPSignatureSubpacketGenerator subpackets = new PGPSignatureSubpacketGenerator();
        subpackets.setSignatureCreationTime(false, creation);
        subpackets.setIssuerFingerprint(false, signer.getPublicKey());
        return subpackets;
    }

    private static PGPSignatureGenerator signatureGenerator(PGPSecretKeyRing signer, int type,
            PGPSignatureSubpacketGenerator hashed) throws PGPException {
        PGPSecretKey key = signer.getSecretKey();
        PGPSignatureGenerator generator = new PGPSignatureGenerator(new BcPGPContentSignerBuilder(
                key.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA512), key.getPublicKey());
        generator.init(type, key.extractPrivateKey(null));

        generator.setHashedSubpackets(hashed.generate());
        PGPSignatureSubpacketGenerator unhashed = new PGPSignatureSubpacketGenerator();
        unhashed.setIssuerKeyID(false, key.getKeyID());
        generator.setUnhashedSubpackets(unhashed.generate());
        return generator;
    }

    public static byte[] literalData(byte[] data) throws IOException {
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        try (OutputStream out = new PGPLiteralDataGenerator().open(packet, PGPLiteralData.BINARY, "", data.length,
                new Date(0))) {
            out.write(data);
        }
        return packet.toByteArray();
    }

    public static byte[] compress(byte[] packets) throws IOException, PGPException {
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        try (OutputStream out = new PGPCompressedDataGenerator(CompressionAlgorithmTags.ZIP).open(packet)) {
            out.write(packets);
        }
        return packet.toByteArray();
    }

    public static byte[] encrypt(byte[] packets, PGPPublicKeyRing recipient) throws IOException, PGPException {
        return encrypt(packets, recipient, true);
    }

    public static byte[] encrypt(byte[] packets, PGPPublicKeyRing recipient, boolean isIntegrityProtected)
            throws IOException, PGPException {
        PGPEncryptedDataGenerator generator = new PGPEncryptedDataGenerator(new BcPGPDataEncryptorBuilder(
                SymmetricKeyAlgorithmTags.AES_256).setWithIntegrityPacket(isIntegrityProtected).setSecureRandom(RANDOM));
        generator.addMethod(new BcPublicKeyKeyEncryptionMethodGenerator(getEncryptionKey(recipient)));
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        try (OutputStream out = generator.open(message, packets.length)) {
            out.write(packets);
        }
        return message.toByteArray();
    }

    private static PGPPublicKey getEncryptionKey(PGPPublicKeyRing recipient) {
        for (Iterator<PGPPublicKey> keys = recipient.getPublicKeys(); keys.hasNext();) {
            PGPPublicKey key = keys.next();
            if (key.isEncryptionKey() && !key.isMasterKey()) {
                return key;
            }
        }
        throw new IllegalArgumentException("There is no subkey for the encryption");
    }

    public static byte[] armor(byte[] message) throws IOException {
        ByteArrayOutputStream armored = new ByteArrayOutputStream();
        try (ArmoredOutputStream out = ArmoredOutputStream.builder().build(armored)) {
            out.write(message);
        }
        return armored.toByteArray();
    }

    /**
     * Sign using the cleartext signature framework.
     *
     * @param signer the signer.
     * @param text the text, which consists of a single line.
     * @return the message.
     * @throws IOException if the message can not be written.
     * @throws PGPException if the text can not be signed.
     */
    public static byte[] signCleartext(PGPSecretKeyRing signer, byte[] text) throws IOException, PGPException {
        PGPSignatureGenerator generator = signatureGenerator(signer, PGPSignature.CANONICAL_TEXT_DOCUMENT, new Date());
        generator.update(text);

        ByteArrayOutputStream message = new ByteArrayOutputStream();
        try (ArmoredOutputStream out = ArmoredOutputStream.builder().build(message)) {
            out.beginClearText(HashAlgorithmTags.SHA512);
            out.write(text);
            out.write('\n');
            out.endClearText();
            generator.generate().encode(out);
        }
        return message.toByteArray();
    }
}
