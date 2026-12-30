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

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;

import org.jivesoftware.smackx.ox.store.definition.OpenPgpTrustStore;
import org.jivesoftware.smackx.pubsub.PubSubException;

import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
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
    private final long receivedAt = System.nanoTime();

    /**
     * Create the sender of a message that was just received.
     *
     * @param contact the contact who sent the message.
     */
    OpenPgpMessageSender(OpenPgpContact contact) {
        super(contact.jid, contact.store);
        this.contact = contact;
    }

    // The contact may be a subclass of OpenPgpContact, which is provided by the application.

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
    public void updateKeys(XMPPConnection connection) throws InterruptedException, SmackException.NotConnectedException,
            SmackException.NoResponseException, XMPPException.XMPPErrorException, PubSubException.NotALeafNodeException,
            PubSubException.NotAPubSubNodeException, IOException {
        if (!contact.areKeysUpdatedSince(receivedAt)) {
            contact.updateKeys(connection);
        }
    }
}
