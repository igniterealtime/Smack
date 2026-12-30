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
import java.util.List;

import org.bouncycastle.bcpg.S2K;
import org.bouncycastle.openpgp.PGPKeyRing;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSignature;
import org.jxmpp.jid.BareJid;
import org.pgpainless.PGPainless;
import org.pgpainless.key.OpenPgpV4Fingerprint;
import org.pgpainless.key.info.KeyRingInfo;
import org.pgpainless.policy.Policy;
import org.pgpainless.signature.SignatureUtils;
import org.pgpainless.signature.consumer.SignaturePicker;
import org.pgpainless.signature.subpackets.SignatureSubpacketsUtil;

/**
 * Evaluates keys. These methods throw a {@link RuntimeException} if the key is malformed.
 */
@SuppressWarnings("JavaUtilDate")
public final class OpenPgpKeyUtil {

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
        return isUserIdValid(new KeyRingInfo(key, getLatestAcceptedDate()), "xmpp:" + owner);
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
                || (!SignatureUtils.isHardRevocation(revocation) && creation.after(revocation.getCreationTime()));
    }

    /**
     * Get the date at which a key expires, according to the signatures that it had at a point in time. Like in PGPainless 2.0,
     * this is the date in the latest signature that is either a direct-key signature, or a certification of the first valid
     * User ID. The key does not expire if this signature has no date.
     * <p>
     * Do not use {@link KeyRingInfo#getPrimaryKeyExpirationDate()} for this. It returns the earlier one of two dates, even if
     * it was replaced by a newer one, and also considers revoked User IDs.
     * </p>
     *
     * @param key the key.
     * @param date the point in time, for example when a message was signed.
     * @return the date, or <code>null</code> if the key does not expire.
     */
    public static Date getExpirationDate(PGPKeyRing key, Date date) {
        Policy policy = PGPainless.getPolicy();
        KeyRingInfo currentInfo = new KeyRingInfo(key, getLatestAcceptedDate());
        PGPSignature latest = SignaturePicker.pickCurrentDirectKeySelfSignature(key, policy, date);
        for (String userId : currentInfo.getUserIds()) {
            if (isUserIdValid(currentInfo, userId)) {
                PGPSignature certification = SignaturePicker.pickCurrentUserIdCertificationSignature(key, userId, policy, date);
                if (latest == null || (certification != null
                        && certification.getCreationTime().after(latest.getCreationTime()))) {
                    latest = certification;
                }
                break;
            }
        }
        return latest != null ? SignatureSubpacketsUtil.getKeyExpirationTimeAsDate(latest, key.getPublicKey()) : null;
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
        KeyRingInfo info = new KeyRingInfo(key);
        PGPPublicKey primaryKey = key.getPublicKey();
        if (info.getLatestDirectKeySelfSignature() == null && info.getPossiblyExpiredPrimaryUserId() == null) {
            // The key was created in the future, because our clock was set back. The expiration can not be determined.
            return usableKeys;
        }
        if (!info.isKeyValidlyBound(primaryKey.getKeyID()) || isExpired(info, primaryKey)) {
            return usableKeys;
        }
        for (PGPPublicKey signingKey : info.getSigningSubkeys()) {
            PGPSecretKey secretKey = key.getSecretKey(signingKey.getKeyID());
            if (hasSecretPart(secretKey) && !isExpired(info, signingKey)) {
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
