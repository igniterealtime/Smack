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
package org.jivesoftware.smackx.ox_im;

import org.jivesoftware.smack.packet.Message;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpFingerprint;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;

import org.jxmpp.jid.EntityBareJid;

public interface OxMessageListener {

    /**
     * This method gets invoked, whenever an OX-IM encrypted message gets received.
     * <p>
     * The message is signed by a key of the sender, but not necessarily by one that is trusted, see
     * {@link OpenPgpContact#distrust(OpenPgpFingerprint)}. Smack neither checks the timestamp of the message, see
     * {@link SigncryptElement#getTimestamp()}, nor if the same message was already received before.
     * </p>
     * <p>
     * The messages of a sender are processed one after the other. Therefore, implementations must not wait for a further
     * message of the same sender.
     * </p>
     *
     * @see <a href="https://xmpp.org/extensions/xep-0374.html">
     *     XEP-0374: OpenPGP for XMPP: Instant Messaging (OX-IM)</a>
     * @param sender the JID of the sender. If the current {@link OpenPgpProvider} has a store, then
     * {@link OpenPgpManager#getOpenPgpContact(EntityBareJid)} returns the contact.
     * @param originalMessage the received message that is carrying the encrypted {@link OpenPgpElement}.
     * @param decryptedPayload decrypted {@link SigncryptElement} which is carrying the payload.
     * @param openPgpMessage the decrypted message with its verified signatures.
     */
    void newIncomingOxMessage(EntityBareJid sender,
                              Message originalMessage,
                              SigncryptElement decryptedPayload,
                              OpenPgpMessage openPgpMessage);
}
