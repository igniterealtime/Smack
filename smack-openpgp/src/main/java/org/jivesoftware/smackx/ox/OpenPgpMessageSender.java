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
package org.jivesoftware.smackx.ox;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;

import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpTrustStore;
import org.jivesoftware.smackx.pubsub.PubSubException;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.jxmpp.jid.BareJid;
import org.pgpainless.key.OpenPgpV4Fingerprint;

/**
 * The sender of a received message.
 * <p>
 * The messages of a contact are processed one after the other, and each of them may require an update of the keys. An update
 * that starts after a message was received is sufficient for this message. Otherwise a contact whose server responds slowly
 * or not at all would be able to send messages faster than they are processed.
 * </p>
 */
final class OpenPgpMessageSender extends OpenPgpContact {

    private final OpenPgpContact contact;
    private final long receivedAt;

    /**
     * Create the sender of a received message.
     *
     * @param contact the contact who sent the message.
     * @param receivedAt the point in time at which the message was received, see {@link System#nanoTime()}.
     */
    OpenPgpMessageSender(OpenPgpContact contact, long receivedAt) {
        super(contact.jid, contact.store);
        this.contact = contact;
        this.receivedAt = receivedAt;
    }

    // The contact may be a subclass of OpenPgpContact, which is provided by the application. Therefore, delegate every method.

    @Override
    public PGPPublicKeyRingCollection getAnyPublicKeys() throws IOException, PGPException {
        return contact.getAnyPublicKeys();
    }

    @Override
    public PGPPublicKeyRingCollection getAnnouncedPublicKeys() throws IOException, PGPException {
        return contact.getAnnouncedPublicKeys();
    }

    @Override
    public PGPPublicKeyRingCollection getTrustedAnnouncedKeys() throws IOException, PGPException {
        return contact.getTrustedAnnouncedKeys();
    }

    @Override
    public OpenPgpTrustStore.Trust getTrust(OpenPgpV4Fingerprint fingerprint) throws IOException {
        return contact.getTrust(fingerprint);
    }

    @Override
    protected PGPPublicKeyRingCollection getPublicKeysOfTrustState(PGPPublicKeyRingCollection keys,
                    OpenPgpTrustStore.Trust trust) throws IOException {
        return contact.getPublicKeysOfTrustState(keys, trust);
    }

    @Override
    public BareJid getJid() {
        return contact.getJid();
    }

    @Override
    public Set<OpenPgpV4Fingerprint> getTrustedFingerprints() throws IOException, PGPException {
        return contact.getTrustedFingerprints();
    }

    @Override
    public Set<OpenPgpV4Fingerprint> getUntrustedFingerprints() throws IOException, PGPException {
        return contact.getUntrustedFingerprints();
    }

    @Override
    public Set<OpenPgpV4Fingerprint> getUndecidedFingerprints() throws IOException, PGPException {
        return contact.getUndecidedFingerprints();
    }

    @Override
    public Set<OpenPgpV4Fingerprint> getFingerprintsOfKeysWithState(PGPPublicKeyRingCollection publicKeys,
                    OpenPgpTrustStore.Trust trust) throws IOException {
        return contact.getFingerprintsOfKeysWithState(publicKeys, trust);
    }

    @Override
    public boolean isTrusted(OpenPgpV4Fingerprint fingerprint) throws IOException {
        return contact.isTrusted(fingerprint);
    }

    @Override
    public void trust(OpenPgpV4Fingerprint fingerprint) throws IOException {
        contact.trust(fingerprint);
    }

    @Override
    public void distrust(OpenPgpV4Fingerprint fingerprint) throws IOException {
        contact.distrust(fingerprint);
    }

    @Override
    public boolean hasUndecidedKeys() throws IOException, PGPException {
        return contact.hasUndecidedKeys();
    }

    @Override
    public Map<OpenPgpV4Fingerprint, Throwable> getUnfetchableKeys() {
        return contact.getUnfetchableKeys();
    }

    @Override
    public void updateKeys(XMPPConnection connection, PublicKeysListElement metadata) throws InterruptedException,
                    SmackException.NotConnectedException, SmackException.NoResponseException, IOException {
        contact.updateKeys(connection, metadata);
    }

    @Override
    public void updateKeys(XMPPConnection connection) throws InterruptedException, SmackException.NotConnectedException,
            SmackException.NoResponseException, XMPPException.XMPPErrorException, PubSubException.NotALeafNodeException,
            PubSubException.NotAPubSubNodeException, IOException {
        if (!contact.areKeysUpdatedSince(receivedAt)) {
            contact.updateKeys(connection);
        }
    }
}
