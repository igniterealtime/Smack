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

import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;

import org.bouncycastle.bcpg.S2K;
import org.bouncycastle.openpgp.PGPKeyRing;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.api.OpenPGPCertificate;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentSignature;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPSignatureChain;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPUserId;
import org.jxmpp.jid.BareJid;
import org.pgpainless.PGPainless;
import org.pgpainless.bouncycastle.extensions.PGPSignatureExtensionsKt;
import org.pgpainless.key.info.KeyRingInfo;

/**
 * Evaluates keys. These methods throw a {@link RuntimeException} if the key is malformed.
 */
@SuppressWarnings("JavaUtilDate")
public final class OpenPgpKeyUtil {

    private static final int MAX_SIGNATURE_COMBINATIONS = 1000;

    /**
     * The clock of a contact may be ahead of ours. Accept signatures which are at most this number of milliseconds in the
     * future.
     */
    private static final long CLOCK_TOLERANCE_MILLIS = 5 * 60 * 1000;

    private OpenPgpKeyUtil() {
    }

    /**
     * Get the latest creation time of signatures that are accepted. This applies to the signatures of messages, and also to
     * the ones of a key, since a contact may send its first message right after its key was created. The clock of the contact
     * may be ahead, hence this date is a few minutes in the future.
     *
     * @return the latest accepted creation time.
     */
    public static Date getLatestAcceptedDate() {
        return new Date(System.currentTimeMillis() + CLOCK_TOLERANCE_MILLIS);
    }

    /**
     * Evaluate a key. Always use this method instead of {@link KeyRingInfo#KeyRingInfo(PGPKeyRing)}.
     * <p>
     * PGPainless 2.0.5 throws a NullPointerException if all signatures of the key were created in the future, see
     * {@link #isFromFuture(OpenPGPCertificate)}.
     * </p>
     *
     * @param key the key.
     * @return information about the key.
     */
    public static KeyRingInfo getInfo(PGPKeyRing key) {
        throwIfTooManySignatures(key);
        return new KeyRingInfo(key);
    }

    /**
     * Ensure that a key can be evaluated. This throws a {@link RuntimeException} if the key is malformed.
     *
     * @param key the key.
     */
    public static void throwIfMalformed(PGPKeyRing key) {
        if (!isFromFuture(toCertificate(key))) {
            getInfo(key);
        }
    }

    /**
     * Check if the key has no signature yet, because our clock was set back, or because the clock of the owner is ahead.
     *
     * @param certificate the key.
     * @return <code>true</code> if all signatures were created in the future.
     */
    private static boolean isFromFuture(OpenPGPCertificate certificate) {
        return certificate.getLastModificationDate() == null;
    }

    private static OpenPGPCertificate toCertificate(PGPKeyRing key) {
        throwIfTooManySignatures(key);
        PGPPublicKeyRing publicKeys = key instanceof PGPSecretKeyRing ? ((PGPSecretKeyRing) key).toCertificate()
                : (PGPPublicKeyRing) key;
        return PGPainless.getInstance().toCertificate(publicKeys);
    }

    /**
     * Bouncy Castle creates an object for every combination of a signature on the primary key with a signature on a subkey.
     * Therefore, a key with thousands of signatures, which has a size of less than 200 kB, causes an OutOfMemoryError. This
     * does not include the certifications of User IDs. Keys without direct key signatures, for example the ones of GnuPG,
     * usually have no signature on the primary key.
     *
     * @param key the key.
     */
    private static void throwIfTooManySignatures(PGPKeyRing key) {
        long primaryKeySignatures = 0;
        long subkeySignatures = 0;
        for (Iterator<PGPPublicKey> keys = key.getPublicKeys(); keys.hasNext();) {
            PGPPublicKey publicKey = keys.next();
            for (Iterator<PGPSignature> it = publicKey.getKeySignatures(); it.hasNext(); it.next()) {
                if (publicKey.isMasterKey()) {
                    primaryKeySignatures++;
                } else {
                    subkeySignatures++;
                }
            }
        }
        if (primaryKeySignatures * subkeySignatures > MAX_SIGNATURE_COMBINATIONS) {
            throw new IllegalArgumentException("The key has too many signatures: " + primaryKeySignatures
                    + " on the primary key and " + subkeySignatures + " on the subkeys");
        }
    }

    /**
     * Check if a key has the User ID that XEP-0373 requires, and if this User ID is certified by the key and not revoked.
     * <p>
     * Do not use {@link KeyRingInfo#isUserIdValid(CharSequence)} for this, as its result also depends on other User IDs of
     * the key, and on the expiration of the key. An expired key still belongs to its owner, for example, to verify older
     * messages.
     * </p>
     *
     * @param key the key.
     * @param owner the owner.
     * @return <code>true</code> if the key has the User ID of the owner.
     */
    public static boolean hasUserIdOf(PGPKeyRing key, BareJid owner) {
        return isUserIdValid(toCertificate(key), "xmpp:" + owner);
    }

    private static boolean isUserIdValid(OpenPGPCertificate certificate, String userId) {
        // The certification may expire within the clock tolerance, or it may have been created within it.
        return isUserIdValid(certificate, userId, new Date()) || isUserIdValid(certificate, userId, getLatestAcceptedDate());
    }

    private static boolean isUserIdValid(OpenPGPCertificate certificate, String userIdString, Date date) {
        OpenPGPUserId userId = certificate.getUserId(userIdString);
        if (userId == null) {
            return false;
        }

        // Do not use KeyRingInfo for this, as it can not evaluate the new key of a contact whose clock is ahead.
        OpenPGPSignatureChain certificationChain = userId.getSignatureChains().fromOrigin(certificate.getPrimaryKey())
                .getCertificationAt(date);
        if (certificationChain == null) {
            return false;
        }

        PGPSignature certification = certificationChain.getSignature().getSignature();
        long lifetimeInSeconds = certification.getHashedSubPackets().getSignatureExpirationTime();
        Date creation = certification.getCreationTime();
        if (lifetimeInSeconds != 0 && !new Date(creation.getTime() + lifetimeInSeconds * 1000).after(new Date())) {
            return false;
        }

        OpenPGPComponentSignature revocationSignature = userId.getRevocation(getLatestAcceptedDate());
        PGPSignature revocation = revocationSignature != null ? revocationSignature.getSignature() : null;
        // A User ID can be certified again, unless the revocation is a hard one. This is every revocation without a reason, or
        // with another reason than that the User ID is superseded, retired or no longer valid.
        return revocation == null
                || (!PGPSignatureExtensionsKt.isHardRevocation(revocation) && creation.after(revocation.getCreationTime()));
    }

    /**
     * Get the key without the User IDs that are not valid, for example because they are revoked.
     * <p>
     * Bouncy Castle may consider a revoked User ID to be the primary one, for example if it is the oldest one. It then
     * applies the revocation of this User ID to the whole key.
     * </p>
     *
     * @param key the key.
     * @return the key without the User IDs that are not valid.
     */
    public static PGPPublicKeyRing withoutInvalidUserIds(PGPPublicKeyRing key) {
        return PGPPublicKeyRing.insertPublicKey(key, getPrimaryKeyWithoutInvalidUserIds(key));
    }

    /**
     * See {@link #withoutInvalidUserIds(PGPPublicKeyRing)}.
     *
     * @param key the key.
     * @return the key without the User IDs that are not valid.
     */
    public static PGPSecretKeyRing withoutInvalidUserIds(PGPSecretKeyRing key) {
        return PGPSecretKeyRing.insertOrReplacePublicKey(key, getPrimaryKeyWithoutInvalidUserIds(key));
    }

    private static PGPPublicKey getPrimaryKeyWithoutInvalidUserIds(PGPKeyRing key) {
        PGPPublicKey primaryKey = key.getPublicKey();
        OpenPGPCertificate certificate = toCertificate(key);
        Date now = new Date();
        // Bouncy Castle may consider a User ID to be the primary one that is not valid yet, because the clock of the owner is
        // ahead. Hence, only keep such a User ID if there is no other one.
        boolean hasCurrentUserId = false;
        for (OpenPGPUserId userId : certificate.getAllUserIds()) {
            hasCurrentUserId |= isUserIdValid(certificate, userId.getUserId(), now);
        }
        for (OpenPGPUserId openPgpUserId : certificate.getAllUserIds()) {
            String userId = openPgpUserId.getUserId();
            if (hasCurrentUserId ? !isUserIdValid(certificate, userId, now) : !isUserIdValid(certificate, userId)) {
                PGPPublicKey changedKey = PGPPublicKey.removeCertification(primaryKey, userId);
                // This is null if there is nothing to remove.
                primaryKey = changedKey != null ? changedKey : primaryKey;
            }
        }
        return primaryKey;
    }

    /**
     * Get the keys that can be used to sign. These are the ones which are neither expired nor revoked, and whose secret
     * part is available. Only version 4 keys are supported.
     *
     * @param key the key.
     * @return the primary key or subkeys that can be used to sign.
     */
    public static List<PGPSecretKey> getUsableSigningKeys(PGPSecretKeyRing key) {
        List<PGPSecretKey> usableKeys = new ArrayList<>();
        // Our contacts could not use the signature, see XEP-0373 § 4.1.
        if (key.getPublicKey().getVersion() != 4 || isFromFuture(toCertificate(key))) {
            return usableKeys;
        }
        key = withoutInvalidUserIds(key);
        KeyRingInfo info = getInfo(key);
        PGPPublicKey primaryKey = key.getPublicKey();
        if (!info.isKeyValidlyBound(primaryKey.getKeyIdentifier()) || isExpired(info, primaryKey)) {
            return usableKeys;
        }
        for (OpenPGPComponentKey signingKey : info.getSigningSubkeys()) {
            PGPSecretKey secretKey = key.getSecretKey(signingKey.getKeyIdentifier());
            if (signingKey.getPGPPublicKey().getVersion() == 4 && hasSecretPart(secretKey)
                            && !isExpired(info, signingKey.getPGPPublicKey())) {
                usableKeys.add(secretKey);
            }
        }
        return usableKeys;
    }

    private static boolean isExpired(KeyRingInfo info, PGPPublicKey key) {
        Date expiration = info.getSubkeyExpirationDate(key.getKeyIdentifier());
        return expiration != null && !expiration.after(new Date());
    }

    /**
     * Get the fingerprint of a key.
     *
     * @param key the key.
     * @return the fingerprint of the primary key.
     * @throws IllegalArgumentException if this is not a version 4 key.
     */
    public static OpenPgpV4Fingerprint getFingerprint(PGPKeyRing key) {
        return OpenPgpV4Fingerprint.fromBytes(key.getPublicKey().getFingerprint());
    }

    /**
     * Check if the secret part of a key is available. It may be missing if it is stored on a smart card, or if it is only
     * kept offline.
     *
     * @param secretKey the secret key, may be <code>null</code>.
     * @return <code>true</code> if the secret part is available.
     */
    public static boolean hasSecretPart(PGPSecretKey secretKey) {
        if (secretKey == null || secretKey.isPrivateKeyEmpty()) {
            return false;
        }
        S2K s2k = secretKey.getS2K();
        return s2k == null || s2k.getType() != S2K.GNU_DUMMY_S2K;
    }
}
