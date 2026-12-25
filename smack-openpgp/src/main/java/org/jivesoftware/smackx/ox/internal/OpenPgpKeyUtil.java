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

import org.bouncycastle.bcpg.S2K;
import org.bouncycastle.openpgp.PGPKeyRing;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.api.OpenPGPCertificate.OpenPGPComponentKey;
import org.jxmpp.jid.BareJid;
import org.pgpainless.bouncycastle.extensions.PGPSignatureExtensionsKt;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.info.KeyRingInfo;

/**
 * Evaluates keys. These methods throw a {@link RuntimeException} if the key is malformed.
 */
@SuppressWarnings("JavaUtilDate")
public final class OpenPgpKeyUtil {

    private static final int MAX_SIGNATURE_COMBINATIONS = 1000;

    private OpenPgpKeyUtil() {
    }

    /**
     * Evaluate a key. Always use this method instead of {@link KeyRingInfo#KeyRingInfo(PGPKeyRing)}.
     * <p>
     * Bouncy Castle creates an object for every combination of a signature on the primary key with a signature on a subkey.
     * Therefore, a key with thousands of signatures, which has a size of less than 200 kB, causes an OutOfMemoryError. This
     * does not include the certifications of User IDs. Keys without direct key signatures, for example the ones of GnuPG,
     * usually have no signature on the primary key.
     * </p>
     *
     * @param key the key.
     * @return information about the key.
     */
    public static KeyRingInfo getInfo(PGPKeyRing key) {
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
        return new KeyRingInfo(key);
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
        return isUserIdValid(getInfo(key), "xmpp:" + owner);
    }

    private static boolean isUserIdValid(KeyRingInfo info, String userId) {
        PGPSignature certification = info.getLatestUserIdCertification(userId);
        if (certification == null) {
            return false;
        }

        long lifetimeInSeconds = certification.getHashedSubPackets().getSignatureExpirationTime();
        Date creation = certification.getCreationTime();
        if (lifetimeInSeconds != 0 && !new Date(creation.getTime() + lifetimeInSeconds * 1000).after(new Date())) {
            return false;
        }

        PGPSignature revocation = info.getUserIdRevocation(userId);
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
        KeyRingInfo info = getInfo(key);
        for (String userId : info.getUserIds()) {
            if (!isUserIdValid(info, userId)) {
                PGPPublicKey changedKey = PGPPublicKey.removeCertification(primaryKey, userId);
                // This is null if there is nothing to remove.
                primaryKey = changedKey != null ? changedKey : primaryKey;
            }
        }
        return primaryKey;
    }

    /**
     * Get the keys that can be used to sign. These are the ones which are neither expired nor revoked, and whose secret
     * part is available.
     *
     * @param key the key.
     * @return the primary key or subkeys that can be used to sign.
     */
    public static List<PGPSecretKey> getUsableSigningKeys(PGPSecretKeyRing key) {
        List<PGPSecretKey> usableKeys = new ArrayList<>();
        key = withoutInvalidUserIds(key);
        KeyRingInfo info = getInfo(key);
        PGPPublicKey primaryKey = key.getPublicKey();
        if (!info.isKeyValidlyBound(primaryKey.getKeyIdentifier()) || isExpired(info, primaryKey)) {
            return usableKeys;
        }
        for (OpenPGPComponentKey signingKey : info.getSigningSubkeys()) {
            PGPSecretKey secretKey = key.getSecretKey(signingKey.getKeyIdentifier());
            if (hasSecretPart(secretKey) && !isExpired(info, signingKey.getPGPPublicKey())) {
                usableKeys.add(secretKey);
            }
        }
        return usableKeys;
    }

    private static boolean isExpired(KeyRingInfo info, PGPPublicKey key) {
        Date expiration = info.getSubkeyExpirationDate(new OpenPgpV4Fingerprint(key));
        return expiration != null && !expiration.after(new Date());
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
