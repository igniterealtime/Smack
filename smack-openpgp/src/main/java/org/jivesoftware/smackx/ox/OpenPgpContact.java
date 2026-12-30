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
package org.jivesoftware.smackx.ox;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.exception.MissingUserIdOnKeyException;
import org.jivesoftware.smackx.ox.internal.OpenPgpKeyUtil;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpTrustStore;
import org.jivesoftware.smackx.ox.util.OpenPgpPubSubUtil;
import org.jivesoftware.smackx.pubsub.LeafNode;
import org.jivesoftware.smackx.pubsub.PubSubException;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.jxmpp.jid.BareJid;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * The OpenPgpContact is sort of a specialized view on the OpenPgpStore, which gives you access to the information
 * about the user. It also allows contact-specific actions like fetching the contacts keys from PubSub etc.
 */
public class OpenPgpContact {

    private static final Logger LOGGER = Logger.getLogger(OpenPgpContact.class.getName());

    /**
     * The maximum number of keys a contact can announce.
     */
    private static final int MAX_ANNOUNCED_KEYS = 32;

    /**
     * The maximum length of a Base64 encoded key. According to XEP-0373 § 7.2, keys usually have some tens of kilobytes.
     */
    private static final int MAX_KEY_LENGTH = 1024 * 1024;

    protected final BareJid jid;
    protected final OpenPgpStore store;
    protected final Map<OpenPgpV4Fingerprint, Throwable> unfetchableKeys = new ConcurrentHashMap<>();

    private final Map<OpenPgpV4Fingerprint, FailedFetch> failedFetches = new ConcurrentHashMap<>();

    private final Object fetchDatesLock = new Object();

    /**
     * The time after which a key that could not be fetched is requested again, unless the contact announces a new version
     * earlier. Every message of the contact may cause an update of the keys. Only changed by tests.
     */
    long retryDelayNanos = TimeUnit.HOURS.toNanos(1);

    /**
     * The time after which no further keys are requested. The server of the contact could delay every response. Only changed
     * by tests.
     */
    long maxUpdateNanos = TimeUnit.SECONDS.toNanos(60);

    /**
     * The point in time at which the last update of the keys was started, see {@link System#nanoTime()}.
     */
    private volatile Long lastKeyUpdate;

    /**
     * Create a new OpenPgpContact.
     *
     * @param jid {@link BareJid} of the contact.
     * @param store {@link OpenPgpStore}.
     */
    public OpenPgpContact(BareJid jid, OpenPgpStore store) {
        this.jid = jid;
        this.store = store;
    }

    /**
     * Return the jid of the contact.
     *
     * @return the jid of the contact.
     */
    public BareJid getJid() {
        return jid;
    }

    /**
     * Return any available public keys of the user. The result might also contain outdated or invalid keys.
     *
     * @return any keys of the contact.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public PGPPublicKeyRingCollection getAnyPublicKeys() throws IOException, PGPException {
        return store.getPublicKeysOf(jid);
    }

    /**
     * Return any announced public keys. This is the set returned by {@link #getAnyPublicKeys()} with non-announced
     * keys and keys which lack a user-id with the contacts jid removed.
     *
     * @return announced keys of the contact
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    public PGPPublicKeyRingCollection getAnnouncedPublicKeys() throws IOException, PGPException {
        PGPPublicKeyRingCollection anyKeys = getAnyPublicKeys();
        if (anyKeys == null) {
            // None of the announced keys could be fetched and imported.
            return null;
        }
        Map<OpenPgpV4Fingerprint, Date> announced = store.getAnnouncedFingerprintsOf(jid);

        PGPPublicKeyRingCollection announcedKeysCollection = null;
        for (PGPPublicKeyRing ring : anyKeys) {
            // Do not search for a key ID, as it could also be the one of a subkey.
            if (!isOneOf(announced.keySet(), ring)) continue;

            if (!OpenPgpKeyUtil.hasUserIdOf(ring, getJid())) {
                LOGGER.log(Level.FINE, "Ignore key " + Long.toHexString(ring.getPublicKey().getKeyID()) +
                        " as it lacks the user-id \"xmpp:" + getJid() + "\"");
                continue;
            }

            if (announcedKeysCollection == null) {
                announcedKeysCollection = new PGPPublicKeyRingCollection(Collections.singleton(ring));
            } else {
                announcedKeysCollection = PGPPublicKeyRingCollection.addPublicKeyRing(announcedKeysCollection, ring);
            }
        }

        return announcedKeysCollection;
    }

    /**
     * Check if a key is identified by one of the given fingerprints.
     *
     * @param fingerprints the fingerprints of primary keys.
     * @param keyRing the key.
     * @return <code>true</code> if one of the fingerprints is the one of the primary key.
     */
    private static boolean isOneOf(Set<OpenPgpV4Fingerprint> fingerprints, PGPPublicKeyRing keyRing) {
        return keyRing.getPublicKey().getVersion() == 4 && fingerprints.contains(new OpenPgpV4Fingerprint(keyRing));
    }

    /**
     * Return a {@link PGPPublicKeyRingCollection}, which contains all keys from {@code keys}, which are marked with the
     * {@link OpenPgpTrustStore.Trust} state of {@code trust}.
     *
     * @param keys {@link PGPPublicKeyRingCollection}
     * @param trust {@link OpenPgpTrustStore.Trust}
     *
     * @return all keys from {@code keys} with trust state {@code trust}.
     *
     * @throws IOException IO error
     */
    protected PGPPublicKeyRingCollection getPublicKeysOfTrustState(PGPPublicKeyRingCollection keys,
                                                                   OpenPgpTrustStore.Trust trust)
            throws IOException {

        if (keys == null) {
            return null;
        }

        Set<PGPPublicKeyRing> toRemove = new HashSet<>();
        Iterator<PGPPublicKeyRing> iterator = keys.iterator();
        while (iterator.hasNext()) {
            PGPPublicKeyRing ring = iterator.next();
            OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(ring);
            if (store.getTrust(getJid(), fingerprint) != trust) {
                toRemove.add(ring);
            }
        }

        for (PGPPublicKeyRing ring : toRemove) {
            keys = PGPPublicKeyRingCollection.removePublicKeyRing(keys, ring);
        }

        if (!keys.iterator().hasNext()) {
            return null;
        }

        return keys;
    }

    /**
     * Return a {@link PGPPublicKeyRingCollection} which contains all public keys of the contact, which are announced,
     * as well as marked as {@link OpenPgpStore.Trust#trusted}.
     *
     * @return announced, trusted keys.
     *
     * @throws IOException IO error
     * @throws PGPException PGP error
     */
    public PGPPublicKeyRingCollection getTrustedAnnouncedKeys()
            throws IOException, PGPException {
        PGPPublicKeyRingCollection announced = getAnnouncedPublicKeys();
        PGPPublicKeyRingCollection trusted = getPublicKeysOfTrustState(announced, OpenPgpTrustStore.Trust.trusted);
        return trusted;
    }

    /**
     * Return a {@link Set} of {@link OpenPgpV4Fingerprint}s of all keys of the contact, which have the trust state
     * {@link OpenPgpStore.Trust#trusted}.
     *
     * @return trusted fingerprints
     *
     * @throws IOException IO error
     * @throws PGPException PGP error
     */
    public Set<OpenPgpV4Fingerprint> getTrustedFingerprints()
            throws IOException, PGPException {
        return getFingerprintsOfKeysWithState(getAnyPublicKeys(), OpenPgpTrustStore.Trust.trusted);
    }

    /**
     * Return a {@link Set} of {@link OpenPgpV4Fingerprint}s of all keys of the contact, which have the trust state
     * {@link OpenPgpStore.Trust#untrusted}.
     *
     * @return untrusted fingerprints
     *
     * @throws IOException IO error
     * @throws PGPException PGP error
     */
    public Set<OpenPgpV4Fingerprint> getUntrustedFingerprints()
            throws IOException, PGPException {
        return getFingerprintsOfKeysWithState(getAnyPublicKeys(), OpenPgpTrustStore.Trust.untrusted);
    }

    /**
     * Return a {@link Set} of {@link OpenPgpV4Fingerprint}s of all keys of the contact, which have the trust state
     * {@link OpenPgpStore.Trust#undecided}.
     *
     * @return undecided fingerprints
     *
     * @throws IOException IO error
     * @throws PGPException PGP error
     */
    public Set<OpenPgpV4Fingerprint> getUndecidedFingerprints()
            throws IOException, PGPException {
        return getFingerprintsOfKeysWithState(getAnyPublicKeys(), OpenPgpTrustStore.Trust.undecided);
    }

    /**
     * Return a {@link Set} of {@link OpenPgpV4Fingerprint}s of all keys in {@code publicKeys}, which are marked with the
     * {@link OpenPgpTrustStore.Trust} of {@code trust}.
     *
     * @param publicKeys {@link PGPPublicKeyRingCollection} of keys which are iterated.
     * @param trust {@link OpenPgpTrustStore.Trust} state.
     * @return {@link Set} of fingerprints
     *
     * @throws IOException IO error
     */
    public Set<OpenPgpV4Fingerprint> getFingerprintsOfKeysWithState(PGPPublicKeyRingCollection publicKeys,
                                                                    OpenPgpTrustStore.Trust trust)
            throws IOException {
        PGPPublicKeyRingCollection keys = getPublicKeysOfTrustState(publicKeys, trust);
        Set<OpenPgpV4Fingerprint> fingerprints = new HashSet<>();

        if (keys == null) {
            return fingerprints;
        }

        for (PGPPublicKeyRing ring : keys) {
            fingerprints.add(new OpenPgpV4Fingerprint(ring));
        }

        return fingerprints;
    }

    /**
     * Determine the {@link OpenPgpTrustStore.Trust} state of the key identified by the {@code fingerprint}. See
     * {@link #distrust(OpenPgpV4Fingerprint)} on how to use it for received messages.
     *
     * @param fingerprint {@link OpenPgpV4Fingerprint} of the key
     * @return trust record
     *
     * @throws IOException IO error
     */
    public OpenPgpTrustStore.Trust getTrust(OpenPgpV4Fingerprint fingerprint)
            throws IOException {
        return store.getTrust(getJid(), fingerprint);
    }

    /**
     * Determine, whether the key identified by the {@code fingerprint} is marked as
     * {@link OpenPgpTrustStore.Trust#trusted} or not.
     *
     * @param fingerprint {@link OpenPgpV4Fingerprint} of the key
     * @return true, if the key is marked as trusted, false otherwise
     *
     * @throws IOException IO error
     */
    public boolean isTrusted(OpenPgpV4Fingerprint fingerprint)
            throws IOException {
        return getTrust(fingerprint) == OpenPgpTrustStore.Trust.trusted;
    }

    /**
     * Mark a key as {@link OpenPgpStore.Trust#trusted}.
     *
     * @param fingerprint {@link OpenPgpV4Fingerprint} of the key to mark as trusted.
     *
     * @throws IOException IO error
     */
    public void trust(OpenPgpV4Fingerprint fingerprint)
            throws IOException {
        store.setTrust(getJid(), fingerprint, OpenPgpTrustStore.Trust.trusted);
    }

    /**
     * Mark a key as {@link OpenPgpStore.Trust#untrusted}.
     * <p>
     * No messages are encrypted to this key any more. But the trust state is not checked when a message is received.
     * Messages that are signed with this key are still accepted and passed to the listeners, like the ones that are signed
     * with an {@link OpenPgpStore.Trust#undecided} key. Use the {@link OpenPgpMessage} that is passed to the listener to
     * determine the trust state of the keys that were used to sign the message:
     * </p>
     * <pre>
     * {@code
     * OpenPgpContact contact = openPgpManager.getOpenPgpContact(sender);
     * for (OpenPgpSignatureInfo signature : openPgpMessage.getVerifiedSignatures()) {
     *     String fingerprint = signature.getCertificateFingerprint();
     *     OpenPgpTrustStore.Trust trust = contact.getTrust(new OpenPgpV4Fingerprint(fingerprint));
     *     ...
     * }
     * }
     * </pre>
     *
     * @param fingerprint {@link OpenPgpV4Fingerprint} of the key to mark as untrusted.
     *
     * @throws IOException IO error
     */
    public void distrust(OpenPgpV4Fingerprint fingerprint)
            throws IOException {
        store.setTrust(getJid(), fingerprint, OpenPgpTrustStore.Trust.untrusted);
    }

    /**
     * Determine, whether there are keys available, for which we did not yet decided whether to trust them or not.
     *
     * @return more than 0 keys with trust state {@link OpenPgpTrustStore.Trust#undecided}.
     *
     * @throws IOException I/O error reading the keys or trust records.
     * @throws PGPException PGP error reading the keys.
     */
    public boolean hasUndecidedKeys()
            throws IOException, PGPException {
        return getUndecidedFingerprints().size() != 0;
    }

    /**
     * Return a {@link Map} of any unfetchable keys fingerprints and the cause of them not being fetched. Only the keys that
     * were announced when the keys were updated the last time are considered.
     *
     * @return unfetchable keys
     */
    public Map<OpenPgpV4Fingerprint, Throwable> getUnfetchableKeys() {
        return new HashMap<>(unfetchableKeys);
    }

    /**
     * Update the contacts keys by consulting the users PubSub nodes.
     * This method fetches the users metadata node and then tries to fetch any announced keys, unless the store already has
     * the announced version. A key that could not be fetched or imported, see {@link #getUnfetchableKeys()}, is requested
     * again if the contact announces a new version of it, or after an hour. If there are many keys and the server of the
     * contact is slow, then the remaining keys are fetched by the next update.
     *
     * @param connection our {@link XMPPConnection}.
     *
     * @throws InterruptedException In case the thread gets interrupted.
     * @throws SmackException.NotConnectedException in case the connection is not connected.
     * @throws SmackException.NoResponseException in case the server doesn't respond.
     * @throws XMPPException.XMPPErrorException in case of an XMPP protocol error.
     * @throws PubSubException.NotALeafNodeException in case the metadata node is not a {@link LeafNode}.
     * @throws PubSubException.NotAPubSubNodeException in case the metadata node is not a PubSub node.
     * @throws IOException IO is brittle. Also thrown if the contact announces too many keys.
     */
    public void updateKeys(XMPPConnection connection) throws InterruptedException, SmackException.NotConnectedException,
            SmackException.NoResponseException, XMPPException.XMPPErrorException, PubSubException.NotALeafNodeException,
            PubSubException.NotAPubSubNodeException, IOException {
        long start = System.nanoTime();
        boolean isAborted = false;
        try {
            PublicKeysListElement metadata = OpenPgpPubSubUtil.fetchPubkeysList(connection, getJid());
            if (metadata != null) {
                updateKeys(connection, metadata);
            }
        } catch (InterruptedException | SmackException.NotConnectedException e) {
            // This does not tell anything about the keys of the contact, hence do not let others rely on it.
            isAborted = true;
            throw e;
        } finally {
            if (!isAborted) {
                lastKeyUpdate = start;
            }
        }
    }

    /**
     * Check if there was an update of the keys which started after the given point in time. It may have failed, for example
     * because the server of the contact does not respond.
     *
     * @param nanoTime the point in time, see {@link System#nanoTime()}.
     * @return <code>true</code> if there was an update.
     */
    boolean areKeysUpdatedSince(long nanoTime) {
        Long lastKeyUpdate = this.lastKeyUpdate;
        return lastKeyUpdate != null && lastKeyUpdate - nanoTime >= 0;
    }

    /**
     * Update the contacts keys using a prefetched {@link PublicKeysListElement}. See {@link #updateKeys(XMPPConnection)} on
     * which keys are fetched.
     *
     * @param connection our {@link XMPPConnection}.
     * @param metadata pre-fetched OX metadata node of the contact.
     *
     * @throws InterruptedException in case the thread gets interrupted.
     * @throws SmackException.NotConnectedException in case the connection is not connected.
     * @throws SmackException.NoResponseException in case the server doesn't respond.
     * @throws IOException IO is dangerous. Also thrown if the contact announces too many keys. The keys that were announced
     * before are still used in this case.
     */
    @SuppressWarnings("JavaUtilDate")
    public void updateKeys(XMPPConnection connection, PublicKeysListElement metadata)
            throws InterruptedException, SmackException.NotConnectedException, SmackException.NoResponseException,
            IOException {

        long start = System.nanoTime();

        Collection<PublicKeysListElement.PubkeyMetadataElement> announcedKeys = metadata.getMetadata().values();
        if (announcedKeys.size() > MAX_ANNOUNCED_KEYS) {
            throw new IOException(getJid() + " announces " + announcedKeys.size() + " keys, but only " + MAX_ANNOUNCED_KEYS
                    + " are supported");
        }
        Map<OpenPgpV4Fingerprint, Date> announcedDates = new LinkedHashMap<>();
        for (PublicKeysListElement.PubkeyMetadataElement key : announcedKeys) {
            announcedDates.put(key.getV4Fingerprint(), key.getDate());
        }
        store.setAnnouncedFingerprintsOf(getJid(), announcedDates);

        // The contact chooses the fingerprints, hence do not remember the ones that are no longer announced.
        unfetchableKeys.keySet().retainAll(announcedDates.keySet());
        failedFetches.keySet().retainAll(announcedDates.keySet());

        Set<OpenPgpV4Fingerprint> storedKeys = getFingerprintsOfStoredKeys();
        Map<OpenPgpV4Fingerprint, Date> fetchDates = store.getPublicKeyFetchDates(getJid());
        Map<OpenPgpV4Fingerprint, Date> newFetchDates = new HashMap<>();

        try {
            for (Map.Entry<OpenPgpV4Fingerprint, Date> announcedKey : announcedDates.entrySet()) {
                OpenPgpV4Fingerprint fingerprint = announcedKey.getKey();
                Date announcedDate = announcedKey.getValue();

                // Do not check which date is later, as those dates are determined by the clock of the contact.
                if (storedKeys.contains(fingerprint) && isSameDate(announcedDate, fetchDates.get(fingerprint))) {
                    LOGGER.log(Level.FINE, "Skip key " + Long.toHexString(fingerprint.getKeyId()) + " of " + getJid()
                            + " as we already have the most recent version. Last announced: " + announcedDate);
                    unfetchableKeys.remove(fingerprint);
                    continue;
                }

                FailedFetch failedFetch = failedFetches.get(fingerprint);
                if (failedFetch != null && isSameDate(announcedDate, failedFetch.announcedDate)
                        && System.nanoTime() - failedFetch.nanoTime < retryDelayNanos) {
                    LOGGER.log(Level.FINE, "Skip key " + Long.toHexString(fingerprint.getKeyId()) + " of " + getJid()
                            + " as it could not be fetched recently.");
                    continue;
                }

                if (System.nanoTime() - start > maxUpdateNanos) {
                    LOGGER.log(Level.FINE, "Stop fetching the keys of " + getJid() + " as it takes too long.");
                    break;
                }

                Throwable failure;
                try {
                    PubkeyElement key = OpenPgpPubSubUtil.fetchPubkey(connection, getJid(), fingerprint);
                    Objects.requireNonNull(key, "Public key is null.");
                    String encodedKey = key.getDataElement().getB64Data();
                    if (encodedKey.length() > MAX_KEY_LENGTH) {
                        throw new IOException("The key is too large");
                    }
                    PGPPublicKeyRing keyRing = new PGPPublicKeyRing(Base64.decode(encodedKey), new BcKeyFingerprintCalculator());
                    if (!isOneOf(Collections.singleton(fingerprint), keyRing)) {
                        throw new PGPException("The node of the key contains another one");
                    }
                    store.importPublicKey(getJid(), keyRing);
                    failure = null;
                } catch (PubSubException.NotAPubSubNodeException | PubSubException.NotALeafNodeException
                        | XMPPException.XMPPErrorException | PGPException | IOException | MissingUserIdOnKeyException
                        | RuntimeException e) {
                    // PGPainless and Bouncy Castle use unchecked exceptions to report malformed or unsupported keys.
                    failure = e;
                }

                if (failure == null) {
                    unfetchableKeys.remove(fingerprint);
                    failedFetches.remove(fingerprint);
                    newFetchDates.put(fingerprint, announcedDate);
                } else {
                    LOGGER.log(Level.FINE, "Could not fetch or import the key " + Long.toHexString(fingerprint.getKeyId())
                            + " of " + getJid() + ": " + failure);
                    unfetchableKeys.put(fingerprint, failure);
                    failedFetches.put(fingerprint, new FailedFetch(announcedDate));
                }
            }
        } finally {
            // If fetching a key is aborted, then do not fetch the previous ones again.
            addFetchDates(newFetchDates);
        }
    }

    private Set<OpenPgpV4Fingerprint> getFingerprintsOfStoredKeys() throws IOException {
        PGPPublicKeyRingCollection keys;
        try {
            keys = getAnyPublicKeys();
        } catch (PGPException e) {
            throw new IOException("Could not read the keys of " + getJid(), e);
        }

        Set<OpenPgpV4Fingerprint> fingerprints = new HashSet<>();
        if (keys != null) {
            for (PGPPublicKeyRing key : keys) {
                if (key.getPublicKey().getVersion() == 4) {
                    fingerprints.add(new OpenPgpV4Fingerprint(key));
                }
            }
        }
        return fingerprints;
    }

    /**
     * Add the dates of the fetched keys to the store. Another update of the keys can run at the same time, therefore the
     * other dates must not be changed.
     *
     * @param newFetchDates the dates to add.
     * @throws IOException if an I/O error occurs.
     */
    private void addFetchDates(Map<OpenPgpV4Fingerprint, Date> newFetchDates) throws IOException {
        if (newFetchDates.isEmpty()) {
            return;
        }
        synchronized (fetchDatesLock) {
            Map<OpenPgpV4Fingerprint, Date> fetchDates = store.getPublicKeyFetchDates(getJid());
            fetchDates.putAll(newFetchDates);
            store.setPublicKeyFetchDates(getJid(), fetchDates);
        }
    }

    @SuppressWarnings("JavaUtilDate")
    private static boolean isSameDate(Date announcedDate, Date otherDate) {
        return otherDate != null && announcedDate.getTime() == otherDate.getTime();
    }

    /**
     * An attempt to fetch a key that was not successful.
     */
    private static final class FailedFetch {
        private final Date announcedDate;
        private final long nanoTime = System.nanoTime();

        private FailedFetch(Date announcedDate) {
            this.announcedDate = announcedDate;
        }
    }
}
