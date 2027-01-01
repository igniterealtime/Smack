/*
 *
 * Copyright 2018 Paul Schaub.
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
package org.jivesoftware.smackx.ox.store.abstr;

import java.io.IOException;
import java.security.InvalidAlgorithmParameterException;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.KeyRingMerger;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpKeyStore;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPKeyRing;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKeyRing;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.jxmpp.jid.BareJid;
import org.pgpainless.PGPainless;
import org.pgpainless.algorithm.AEADCipherMode;
import org.pgpainless.algorithm.AlgorithmSuite;
import org.pgpainless.algorithm.Feature;
import org.pgpainless.policy.Policy;

/**
 * Abstract {@link OpenPgpKeyStore}, which caches the keys.
 * <p>
 * This class is thread-safe. As the key objects of Bouncy Castle are not, not even if they are only used to verify a
 * signature, every caller gets its own copy of the keys. The cached objects must only be used while holding the lock of
 * this object, and must never be handed out.
 * </p>
 */
public abstract class AbstractOpenPgpKeyStore implements OpenPgpKeyStore {

    protected static final Logger LOGGER = Logger.getLogger(AbstractOpenPgpKeyStore.class.getName());

    protected Map<BareJid, PGPPublicKeyRingCollection> publicKeyRingCollections = new HashMap<>();
    protected Map<BareJid, PGPSecretKeyRingCollection> secretKeyRingCollections = new HashMap<>();
    protected Map<BareJid, Map<OpenPgpV4Fingerprint, Date>> keyFetchDates = new HashMap<>();

    /**
     * Ensures that only one key of a user is imported at the same time. May be locked before this object, but not after it.
     */
    private final Map<BareJid, Object> importLocks = new HashMap<>();

    /**
     * Read a {@link PGPPublicKeyRingCollection} from local storage.
     * This method returns null, if no keys were found.
     *
     * @param owner owner of the keys
     * @return public keys
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    protected abstract PGPPublicKeyRingCollection readPublicKeysOf(BareJid owner) throws IOException, PGPException;

    /**
     * Write the {@link PGPPublicKeyRingCollection} of a user to local storage.
     *
     * @param owner owner of the keys
     * @param publicKeys keys
     *
     * @throws IOException IO is dangerous
     */
    protected abstract void writePublicKeysOf(BareJid owner, PGPPublicKeyRingCollection publicKeys) throws IOException;

    /**
     * Read a {@link PGPSecretKeyRingCollection} from local storage.
     * This method returns null, if no keys were found.
     *
     * @param owner owner of the keys
     * @return secret keys
     *
     * @throws LostSecretKeysException if the keys were lost, so that nothing would be overwritten by storing others
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    protected abstract PGPSecretKeyRingCollection readSecretKeysOf(BareJid owner) throws IOException, PGPException;

    /**
     * Write the {@link PGPSecretKeyRingCollection} of a user to local storage.
     *
     * @param owner owner of the keys
     * @param secretKeys secret keys
     *
     * @throws IOException IO is dangerous
     */
    protected abstract void writeSecretKeysOf(BareJid owner, PGPSecretKeyRingCollection secretKeys) throws IOException;

    /**
     * Read the key fetch dates for a users keys from local storage.
     *
     * @param owner owner
     * @return fetch dates for the owners keys
     *
     * @throws IOException IO is dangerous
     */
    protected abstract Map<OpenPgpV4Fingerprint, Date> readKeyFetchDates(BareJid owner) throws IOException;

    /**
     * Write the key fetch dates for a users keys to local storage.
     *
     * @param owner owner
     * @param dates fetch dates for the owners keys
     *
     * @throws IOException IO is dangerous
     */
    protected abstract void writeKeyFetchDates(BareJid owner, Map<OpenPgpV4Fingerprint, Date> dates) throws IOException;

    @Override
    public synchronized Map<OpenPgpV4Fingerprint, Date> getPublicKeyFetchDates(BareJid contact) throws IOException {
        Map<OpenPgpV4Fingerprint, Date> dates = keyFetchDates.get(contact);
        if (dates == null) {
            dates = readKeyFetchDates(contact);
            keyFetchDates.put(contact, dates);
        }
        return new HashMap<>(dates);
    }

    @Override
    public synchronized void setPublicKeyFetchDates(BareJid contact, Map<OpenPgpV4Fingerprint, Date> dates) throws IOException {
        writeKeyFetchDates(contact, dates);
        keyFetchDates.put(contact, dates != null ? new HashMap<>(dates) : null);
    }

    @Override
    public synchronized PGPPublicKeyRingCollection getPublicKeysOf(BareJid owner) throws IOException, PGPException {
        PGPPublicKeyRingCollection keys = publicKeyRingCollections.get(owner);
        if (keys == null) {
            keys = readPublicKeysOf(owner);
            if (keys == null) {
                return null;
            }
            publicKeyRingCollections.put(owner, keys);
        }
        return copyOf(keys);
    }

    @Override
    public synchronized PGPSecretKeyRingCollection getSecretKeysOf(BareJid owner) throws IOException, PGPException {
        PGPSecretKeyRingCollection keys = secretKeyRingCollections.get(owner);
        if (keys == null) {
            keys = readSecretKeysOf(owner);
            if (keys == null) {
                return null;
            }
            secretKeyRingCollections.put(owner, keys);
        }
        return copyOf(keys);
    }

    @Override
    public void importSecretKey(BareJid owner, PGPSecretKeyRing secretKeys)
            throws IOException, PGPException, MissingUserIdOnKeyException {
        throwIfNotVersion4(secretKeys);

        synchronized (getImportLock(owner)) {
            PGPSecretKeyRing storedKeys = find(getSecretKeysForImport(owner), secretKeys);
            if (storedKeys != null) {
                secretKeys = KeyRingMerger.merge(storedKeys, secretKeys);
            } else if (!OpenPgpKeyUtil.hasUserIdOf(secretKeys, owner)) {
                throw new MissingUserIdOnKeyException(owner, OpenPgpKeyUtil.getFingerprint(secretKeys));
            }
            putSecretKey(owner, secretKeys);
        }
    }

    @Override
    public void importPublicKey(BareJid owner, PGPPublicKeyRing publicKeys) throws IOException, PGPException, MissingUserIdOnKeyException {
        throwIfNotVersion4(publicKeys);

        // Do not evaluate the key while holding the lock of this object. The contact chooses the size of the key, and all
        // messages, also the ones of other contacts, would have to wait until the evaluation is finished.
        synchronized (getImportLock(owner)) {
            PGPPublicKeyRing storedKeys = find(getPublicKeysOf(owner), publicKeys);
            publicKeys = KeyRingMerger.merge(storedKeys, publicKeys);
            if (storedKeys == null && !OpenPgpKeyUtil.hasUserIdOf(publicKeys, owner)) {
                throw new MissingUserIdOnKeyException(owner, OpenPgpKeyUtil.getFingerprint(publicKeys));
            }
            putPublicKey(owner, publicKeys);

            // If another client changes an own key, then only the public part is published. But the key that is used to
            // sign is selected from the secret keys, so those have to be changed too.
            PGPSecretKeyRing storedSecretKeys = find(getSecretKeysOf(owner), publicKeys);
            if (storedSecretKeys != null) {
                PGPSecretKeyRing secretKeys = KeyRingMerger.merge(storedSecretKeys, publicKeys);
                if (!Arrays.equals(secretKeys.getEncoded(), storedSecretKeys.getEncoded())) {
                    putSecretKey(owner, secretKeys);
                }
            }
        }
    }

    @Override
    public synchronized PGPPublicKeyRing getPublicKeyRing(BareJid owner, OpenPgpV4Fingerprint fingerprint) throws IOException, PGPException {
        PGPPublicKeyRingCollection publicKeyRings = getPublicKeysOf(owner);

        if (publicKeyRings != null) {
            return publicKeyRings.getPublicKeyRing(fingerprint.getKeyId());
        }

        return null;
    }

    @Override
    public synchronized PGPSecretKeyRing getSecretKeyRing(BareJid owner, OpenPgpV4Fingerprint fingerprint) throws IOException, PGPException {
        PGPSecretKeyRingCollection secretKeyRings = getSecretKeysOf(owner);

        if (secretKeyRings != null) {
            return secretKeyRings.getSecretKeyRing(fingerprint.getKeyId());
        }

        return null;
    }

    @Override
    public synchronized void deletePublicKeyRing(BareJid owner, OpenPgpV4Fingerprint fingerprint) throws IOException, PGPException {
        PGPPublicKeyRingCollection publicKeyRings = getPublicKeysOf(owner);
        if (publicKeyRings != null && publicKeyRings.contains(fingerprint.getKeyId())) {
            publicKeyRings = PGPPublicKeyRingCollection.removePublicKeyRing(publicKeyRings, publicKeyRings.getPublicKeyRing(fingerprint.getKeyId()));
            if (!publicKeyRings.iterator().hasNext()) {
                publicKeyRings = null;
            }
            setPublicKeysOf(owner, publicKeyRings);
        }
    }

    @Override
    public synchronized void deleteSecretKeyRing(BareJid owner, OpenPgpV4Fingerprint fingerprint) throws IOException, PGPException {
        PGPSecretKeyRingCollection secretKeyRings = getSecretKeysOf(owner);
        if (secretKeyRings != null && secretKeyRings.contains(fingerprint.getKeyId())) {
            secretKeyRings = PGPSecretKeyRingCollection.removeSecretKeyRing(secretKeyRings, secretKeyRings.getSecretKeyRing(fingerprint.getKeyId()));
            if (!secretKeyRings.iterator().hasNext()) {
                secretKeyRings = null;
            }
            setSecretKeysOf(owner, secretKeyRings);
        }
    }

    @Override
    public PGPSecretKeyRing generateKeyRing(BareJid owner)
            throws PGPException, NoSuchAlgorithmException, InvalidAlgorithmParameterException {
        // The key may also be used by other clients of the owner, see XEP-0373 § 5. Hence only announce support for the
        // features of RFC 4880, which is what XEP-0373 is based on, and not for the ones of RFC 9580.
        Policy policy = PGPainless.getInstance().getAlgorithmPolicy();
        AlgorithmSuite algorithmSuite = policy.getKeyGenerationAlgorithmSuite().modify()
                .overrideFeatures(Feature.MODIFICATION_DETECTION)
                .overrideAeadAlgorithms((Collection<AEADCipherMode>) null)
                .build();
        PGPainless api = new PGPainless(policy.copy().withKeyGenerationAlgorithmSuite(algorithmSuite).build());

        PGPSecretKeyRing key = api.generateKey().modernKeyRing("xmpp:" + owner.toString()).getPGPSecretKeyRing();

        // PGPainless 2.x stores the expiration date also in a direct key signature. However, GnuPG only changes the one in the
        // certification of the User ID, so the expiration could not be extended with it.
        PGPPublicKey primaryKey = key.getPublicKey();
        for (Iterator<PGPSignature> it = primaryKey.getSignaturesOfType(PGPSignature.DIRECT_KEY); it.hasNext();) {
            primaryKey = PGPPublicKey.removeCertification(primaryKey, it.next());
        }
        return PGPSecretKeyRing.insertOrReplacePublicKey(key, primaryKey);
    }

    private synchronized Object getImportLock(BareJid owner) {
        Object importLock = importLocks.get(owner);
        if (importLock == null) {
            importLock = new Object();
            importLocks.put(owner, importLock);
        }
        return importLock;
    }

    private synchronized void putPublicKey(BareJid owner, PGPPublicKeyRing publicKeys) throws IOException, PGPException {
        PGPPublicKeyRingCollection publicKeyRings = getPublicKeysOf(owner);
        PGPPublicKeyRing storedKeys = find(publicKeyRings, publicKeys);
        if (storedKeys != null) {
            publicKeyRings = PGPPublicKeyRingCollection.removePublicKeyRing(publicKeyRings, storedKeys);
        }
        if (publicKeyRings != null) {
            publicKeyRings = PGPPublicKeyRingCollection.addPublicKeyRing(publicKeyRings, publicKeys);
        } else {
            publicKeyRings = new PGPPublicKeyRingCollection(Collections.singleton(publicKeys));
        }
        setPublicKeysOf(owner, publicKeyRings);
    }

    private synchronized void putSecretKey(BareJid owner, PGPSecretKeyRing secretKeys) throws IOException, PGPException {
        PGPSecretKeyRingCollection secretKeyRings = getSecretKeysForImport(owner);
        PGPSecretKeyRing storedKeys = find(secretKeyRings, secretKeys);
        if (storedKeys != null) {
            secretKeyRings = PGPSecretKeyRingCollection.removeSecretKeyRing(secretKeyRings, storedKeys);
        }
        if (secretKeyRings != null) {
            secretKeyRings = PGPSecretKeyRingCollection.addSecretKeyRing(secretKeyRings, secretKeys);
        } else {
            secretKeyRings = new PGPSecretKeyRingCollection(Collections.singleton(secretKeys));
        }
        setSecretKeysOf(owner, secretKeyRings);
    }

    /**
     * If the secret keys were lost, then this is an error for all other methods, so that no new key is generated and
     * published by accident. But it must be possible to import a key, for example the one from a backup.
     *
     * @param owner owner of the keys.
     * @return the stored secret keys, or <code>null</code> if there are none.
     * @throws IOException if the keys could not be read.
     * @throws PGPException if the keys could not be read.
     */
    private PGPSecretKeyRingCollection getSecretKeysForImport(BareJid owner) throws IOException, PGPException {
        try {
            return getSecretKeysOf(owner);
        } catch (LostSecretKeysException e) {
            LOGGER.log(Level.FINE, "Importing a secret key although the stored ones were lost", e);
            return null;
        }
    }

    private void setPublicKeysOf(BareJid owner, PGPPublicKeyRingCollection publicKeys) throws IOException, PGPException {
        PGPPublicKeyRingCollection cachedKeys = publicKeys != null ? copyOf(publicKeys) : null;
        writePublicKeysOf(owner, publicKeys);
        publicKeyRingCollections.put(owner, cachedKeys);
    }

    private void setSecretKeysOf(BareJid owner, PGPSecretKeyRingCollection secretKeys) throws IOException, PGPException {
        PGPSecretKeyRingCollection cachedKeys = secretKeys != null ? copyOf(secretKeys) : null;
        writeSecretKeysOf(owner, secretKeys);
        secretKeyRingCollections.put(owner, cachedKeys);
    }

    private static PGPPublicKeyRingCollection copyOf(PGPPublicKeyRingCollection publicKeys)
            throws IOException, PGPException {
        return new PGPPublicKeyRingCollection(publicKeys.getEncoded(), new BcKeyFingerprintCalculator());
    }

    private static PGPSecretKeyRingCollection copyOf(PGPSecretKeyRingCollection secretKeys)
            throws IOException, PGPException {
        return new PGPSecretKeyRingCollection(secretKeys.getEncoded(), new BcKeyFingerprintCalculator());
    }

    /**
     * Find the stored version of a key.
     *
     * @param storedKeyRings the stored key rings, may be <code>null</code>.
     * @param keyRing the key ring to look for.
     * @param <K> the type of the key ring.
     * @return the key ring with the same primary key, or <code>null</code>.
     */
    private static <K extends PGPKeyRing> K find(Iterable<K> storedKeyRings, PGPKeyRing keyRing) {
        if (storedKeyRings != null) {
            for (K storedKeyRing : storedKeyRings) {
                if (Arrays.equals(storedKeyRing.getPublicKey().getFingerprint(), keyRing.getPublicKey().getFingerprint())) {
                    return storedKeyRing;
                }
            }
        }
        return null;
    }

    /**
     * Keys are identified by their version 4 fingerprint in XEP-0373.
     *
     * @param keyRing the key ring to check.
     * @throws PGPException if the primary key of the key ring is not a version 4 key.
     */
    private static void throwIfNotVersion4(PGPKeyRing keyRing) throws PGPException {
        int version = keyRing.getPublicKey().getVersion();
        if (version != 4) {
            throw new PGPException("Only OpenPGP keys of version 4 are supported, but the key has version " + version);
        }
    }

    /**
     * Thrown if there should be secret keys, but the place where they are stored is empty.
     */
    protected static final class LostSecretKeysException extends IOException {

        private static final long serialVersionUID = 1L;

        public LostSecretKeysException(String message) {
            super(message);
        }
    }
}
