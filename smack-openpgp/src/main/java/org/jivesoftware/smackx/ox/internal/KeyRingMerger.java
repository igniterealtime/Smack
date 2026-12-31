/*
 *
 * Copyright 2026 Florian Schmaus.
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
package org.jivesoftware.smackx.ox.internal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smackx.ox.OpenPgpFingerprint;

import org.bouncycastle.bcpg.KeyIdentifier;
import org.bouncycastle.bcpg.sig.KeyFlags;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.PGPSignatureList;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider;
import org.bouncycastle.util.Arrays;

/**
 * Adds the changes of another version of a key to the stored version. Also used for the first version of a key.
 * <p>
 * Everyone is able to append signatures, User IDs and subkeys to the key of someone else, for example the server which
 * provides the key. Therefore only accept what is signed by the key itself. This is also what GnuPG does by default for
 * keys from a key server, see its option <code>self-sigs-only</code>.
 * </p>
 * <p>
 * Nothing of the stored version is ever removed or changed. Otherwise an outdated or manipulated version of the key would
 * be able to undo a revocation.
 * </p>
 */
public final class KeyRingMerger {

    private static final Logger LOGGER = Logger.getLogger(KeyRingMerger.class.getName());

    private final PGPPublicKey primaryKey;

    /**
     * The signatures that do not have to be verified, because they are already stored, or were verified before.
     */
    private final Set<ByteBuffer> knownSignatures = new HashSet<>();

    /**
     * Combine our version of our own key with the published one. The order of the signatures is not relevant, as it differs
     * between the stores of our clients. Neither are signatures made by other keys, because Smack does not store them.
     *
     * @param fingerprint the fingerprint of the key.
     * @param ownKey our version.
     * @param publishedKey the published version.
     * @return <code>publishedKey</code> if there is nothing to add, <code>ownKey</code> if the published version is not usable or
     *         does not contain anything else, or the merged version.
     */
    public static byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) {
        if (Arrays.areEqual(ownKey, publishedKey)) {
            return publishedKey;
        }

        try {
            PGPPublicKeyRing publishedKeys = new PGPPublicKeyRing(publishedKey, new BcKeyFingerprintCalculator());
            if (!fingerprint.equals(OpenPgpKeyUtil.getFingerprint(publishedKeys))) {
                LOGGER.log(Level.FINE, "The node of the key " + fingerprint + " contains another key");
                return ownKey;
            }
            PGPPublicKeyRing ownKeys = new PGPPublicKeyRing(ownKey, new BcKeyFingerprintCalculator());
            if (containsAllOf(publishedKeys, ownKeys)) {
                return publishedKey;
            }
            if (containsAllOf(ownKeys, publishedKeys)) {
                return ownKey;
            }
            // Another client published a change that we do not know yet.
            return merge(publishedKeys, ownKeys).getEncoded(true);
        } catch (IOException | PGPException | RuntimeException e) {
            LOGGER.log(Level.FINE, "The published key " + fingerprint + " is malformed", e);
            return ownKey;
        }
    }

    /**
     * Check if a version of a key contains everything of another version, as far as the contacts accept it.
     *
     * @param keys the version to check.
     * @param otherKeys the other version of the same key.
     * @return <code>true</code> if merging both versions would not add anything to the first one.
     * @throws IOException if a version is malformed.
     * @throws PGPException if the versions can not be merged.
     */
    private static boolean containsAllOf(PGPPublicKeyRing keys, PGPPublicKeyRing otherKeys)
                    throws IOException, PGPException {
        // Merging a version with itself removes what does not belong to the key.
        return Arrays.areEqual(merge(keys, otherKeys).getEncoded(), merge(keys, keys).getEncoded());
    }

    private KeyRingMerger(PGPPublicKeyRing storedKeys) {
        primaryKey = storedKeys.getPublicKey();
        for (PGPPublicKey storedKey : storedKeys) {
            addKnownSignatures(storedKey, null, storedKey.getKeySignatures());
            for (Iterator<byte[]> it = storedKey.getRawUserIDs(); it.hasNext();) {
                byte[] userId = it.next();
                addKnownSignatures(storedKey, userId, storedKey.getSignaturesForID(userId));
            }
        }
    }

    private void addKnownSignatures(PGPPublicKey key, byte[] userId, Iterator<PGPSignature> signatures) {
        while (signatures.hasNext()) {
            PGPSignature signature = signatures.next();
            try {
                // A secret key may contain signatures without an effect.
                if (isUnprotectedPartValid(signature, key)) {
                    knownSignatures.add(getIdentifier(signature, key, userId));
                }
            } catch (PGPException | RuntimeException e) {
                LOGGER.log(Level.FINE, "Ignoring malformed signature of a stored key", e);
            }
        }
    }

    /**
     * Merge two versions of a public key. The result only contains what is signed by the key itself.
     *
     * @param storedKeys the stored version, or <code>null</code> if there is none.
     * @param importedKeys the imported version.
     * @return the merged version.
     * @throws IOException if the merged version is malformed.
     * @throws PGPException if the versions could not be merged.
     */
    public static PGPPublicKeyRing merge(PGPPublicKeyRing storedKeys, PGPPublicKeyRing importedKeys)
            throws IOException, PGPException {
        PGPPublicKey primaryKey = (storedKeys != null ? storedKeys : importedKeys).getPublicKey();
        // Do not use the first version as it is. If it was manipulated, then this could make all later versions ineffective.
        PGPPublicKeyRing mergedKeys = new PGPPublicKeyRing(Collections.singletonList(withoutSignatures(primaryKey)));
        if (storedKeys != null) {
            // Older versions of Smack did use the first version as it is.
            mergedKeys = add(mergedKeys, storedKeys);
        }
        return evaluate(add(mergedKeys, importedKeys));
    }

    private static PGPPublicKeyRing add(PGPPublicKeyRing keys, PGPPublicKeyRing importedKeys) throws PGPException {
        KeyRingMerger merger = new KeyRingMerger(keys);
        for (PGPPublicKey importedKey : importedKeys) {
            // Note that the imported version may contain the same key multiple times.
            PGPPublicKey knownKey = keys.getPublicKey(importedKey.getFingerprint());
            PGPPublicKey mergedKey = knownKey != null ? knownKey : withoutSignatures(importedKey);

            mergedKey = merger.addNewKeySignatures(mergedKey, importedKey);
            if (mergedKey.isMasterKey()) {
                mergedKey = merger.addNewUserIdSignatures(mergedKey, importedKey);
            }

            // A new subkey without a valid signature does not belong to the key.
            if (mergedKey.getSignatures().hasNext()) {
                keys = PGPPublicKeyRing.insertPublicKey(keys, mergedKey);
            }
        }
        return keys;
    }

    private static PGPPublicKey withoutSignatures(PGPPublicKey key) throws PGPException {
        return new PGPPublicKey(key.getPublicKeyPacket(), new BcKeyFingerprintCalculator());
    }

    private static PGPPublicKeyRing evaluate(PGPPublicKeyRing keys) throws IOException {
        keys = new PGPPublicKeyRing(keys.getEncoded(), new BcKeyFingerprintCalculator());
        // Do not replace a working key with one that can not be evaluated.
        OpenPgpKeyUtil.throwIfMalformed(keys);
        return keys;
    }

    /**
     * Merge two versions of a secret key. If both versions contain the secret part of a key, then the stored one is used.
     * Otherwise importing an old version would also restore its old passphrase.
     *
     * @param storedKeys the stored version.
     * @param importedKeys the imported version.
     * @return the merged version.
     * @throws IOException if the merged version is malformed.
     * @throws PGPException if the versions could not be merged.
     */
    public static PGPSecretKeyRing merge(PGPSecretKeyRing storedKeys, PGPSecretKeyRing importedKeys)
            throws IOException, PGPException {
        // Never remove a stored secret key, not even if it is not signed correctly.
        PGPPublicKeyRing publicKeys = evaluate(add(storedKeys.toCertificate(), importedKeys.toCertificate()));

        List<PGPSecretKey> secretKeys = new ArrayList<>();
        for (PGPPublicKey publicKey : publicKeys) {
            PGPSecretKey storedKey = storedKeys.getSecretKey(publicKey.getFingerprint());
            PGPSecretKey importedKey = importedKeys.getSecretKey(publicKey.getFingerprint());
            PGPSecretKey secretKey = storedKey == null || (!OpenPgpKeyUtil.hasSecretPart(storedKey) && OpenPgpKeyUtil.hasSecretPart(importedKey))
                    ? importedKey : storedKey;
            if (secretKey != null) {
                secretKeys.add(secretKey);
            }
        }

        return withPublicKeys(new PGPSecretKeyRing(secretKeys), publicKeys);
    }

    /**
     * Add the changes of another version of the public key to a secret key.
     *
     * @param storedKeys the stored version of the secret key.
     * @param importedKeys the imported version of the public key.
     * @return the merged version.
     * @throws IOException if the merged version is malformed.
     * @throws PGPException if the versions could not be merged.
     */
    public static PGPSecretKeyRing merge(PGPSecretKeyRing storedKeys, PGPPublicKeyRing importedKeys)
            throws IOException, PGPException {
        return withPublicKeys(storedKeys, evaluate(add(storedKeys.toCertificate(), importedKeys)));
    }

    private static PGPSecretKeyRing withPublicKeys(PGPSecretKeyRing secretKeys, PGPPublicKeyRing publicKeys) {
        for (PGPPublicKey publicKey : publicKeys) {
            // This also adds the subkeys of which only the public part is known.
            secretKeys = PGPSecretKeyRing.insertOrReplacePublicKey(secretKeys, publicKey);
        }
        return secretKeys;
    }

    private PGPPublicKey addNewKeySignatures(PGPPublicKey key, PGPPublicKey importedKey) {
        boolean isPrimaryKey = key.isMasterKey();
        for (Iterator<PGPSignature> it = importedKey.getKeySignatures(); it.hasNext();) {
            PGPSignature signature = it.next();
            if (isNewAndValid(signature, importedKey, null, s -> isPrimaryKey ? s.verifyCertification(primaryKey)
                    : s.verifyCertification(primaryKey, importedKey))) {
                key = PGPPublicKey.addCertification(key, signature);
            }
        }
        return key;
    }

    private PGPPublicKey addNewUserIdSignatures(PGPPublicKey key, PGPPublicKey importedKey) {
        Set<ByteBuffer> userIds = new HashSet<>();
        for (Iterator<byte[]> userIdIt = importedKey.getRawUserIDs(); userIdIt.hasNext();) {
            byte[] userId = userIdIt.next();
            if (!userIds.add(ByteBuffer.wrap(userId))) {
                continue;
            }
            for (Iterator<PGPSignature> it = importedKey.getSignaturesForID(userId); it.hasNext();) {
                PGPSignature signature = it.next();
                if (isNewAndValid(signature, importedKey, userId, s -> s.verifyCertification(userId, primaryKey))) {
                    key = PGPPublicKey.addCertification(key, userId, signature);
                }
            }
        }
        return key;
    }

    private boolean isNewAndValid(PGPSignature signature, PGPPublicKey key, byte[] userId, SignatureVerifier verifier) {
        try {
            ByteBuffer identifier = getIdentifier(signature, key, userId);
            if (knownSignatures.contains(identifier) || !isUnprotectedPartValid(signature, key)) {
                return false;
            }
            signature.init(new BcPGPContentVerifierBuilderProvider(), primaryKey);
            if (!verifier.verify(signature)) {
                return false;
            }
            knownSignatures.add(identifier);
            return true;
        } catch (PGPException | RuntimeException e) {
            // The signature is malformed or unsupported.
            return false;
        }
    }

    /**
     * Check the unhashed subpackets of a signature. They are not protected by the signature, so everyone can change them.
     * If they are wrong, then the signature has no effect. Hence it must not be considered to be known, as this would
     * prevent the correct one from being stored later.
     *
     * @param signature a signature of the primary key.
     * @param key the key that is signed, or whose User ID is signed.
     * @return <code>true</code> if the unhashed subpackets are correct.
     * @throws PGPException if the signature is malformed.
     */
    private boolean isUnprotectedPartValid(PGPSignature signature, PGPPublicKey key) throws PGPException {
        if (signature.getKeyID() != primaryKey.getKeyID()) {
            return false;
        }
        for (KeyIdentifier issuer : signature.getKeyIdentifiers()) {
            if (!issuer.matchesExplicit(primaryKey.getKeyIdentifier())) {
                return false;
            }
        }

        if (signature.getSignatureType() != PGPSignature.SUBKEY_BINDING || !signature.hasSubpackets()
                || (signature.getHashedSubPackets().getKeyFlags() & (KeyFlags.SIGN_DATA | KeyFlags.CERTIFY_OTHER)) == 0) {
            return true;
        }

        // A subkey that is used to sign has to be bound in both directions, see RFC 4880 § 5.2.1. Its signature is often in
        // the unhashed subpackets.
        PGPSignatureList hashedSignatures = signature.getHashedSubPackets().getEmbeddedSignatures();
        PGPSignatureList unhashedSignatures = signature.getUnhashedSubPackets().getEmbeddedSignatures();
        return areSignaturesOfSubkey(hashedSignatures, key) && areSignaturesOfSubkey(unhashedSignatures, key)
                // Do not accept more than one, as otherwise the stored key could grow without a limit, see getIdentifier().
                && (!hashedSignatures.isEmpty() || unhashedSignatures.size() == 1);
    }

    private boolean areSignaturesOfSubkey(PGPSignatureList embeddedSignatures, PGPPublicKey subkey) throws PGPException {
        for (PGPSignature embeddedSignature : embeddedSignatures) {
            if (embeddedSignature.getSignatureType() != PGPSignature.PRIMARYKEY_BINDING) {
                return false;
            }
            embeddedSignature.init(new BcPGPContentVerifierBuilderProvider(), subkey);
            if (!embeddedSignature.verifyCertification(primaryKey, subkey)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Get what identifies a signature, regardless of its unhashed subpackets, as those can be changed by everyone. This
     * includes what is signed, as a signature has no effect if it is attached to something else.
     * <p>
     * The only exception is the signature of a subkey, if it is in the unhashed subpackets. Everyone can replace it with an
     * older one of the subkey, which has no effect if it is expired or uses a weak algorithm.
     * </p>
     *
     * @param signature the signature.
     * @param key the key that is signed, or whose User ID is signed.
     * @param userId the User ID that is signed, or <code>null</code>.
     * @return the identifier of the signature.
     * @throws PGPException if the signature is malformed.
     */
    private static ByteBuffer getIdentifier(PGPSignature signature, PGPPublicKey key, byte[] userId) throws PGPException {
        byte[] signedData = userId != null ? Arrays.concatenate(key.getFingerprint(), userId) : key.getFingerprint();
        byte[] identifier = Arrays.concatenate(signedData, signature.getSignatureTrailer(), signature.getSignature());
        if (signature.getSignatureType() == PGPSignature.SUBKEY_BINDING && signature.hasSubpackets()
                && signature.getHashedSubPackets().getEmbeddedSignatures().isEmpty()) {
            for (PGPSignature embeddedSignature : signature.getUnhashedSubPackets().getEmbeddedSignatures()) {
                identifier = Arrays.concatenate(identifier, embeddedSignature.getSignatureTrailer(),
                        embeddedSignature.getSignature());
            }
        }
        return ByteBuffer.wrap(identifier);
    }

    private interface SignatureVerifier {
        boolean verify(PGPSignature signature) throws PGPException;
    }
}
