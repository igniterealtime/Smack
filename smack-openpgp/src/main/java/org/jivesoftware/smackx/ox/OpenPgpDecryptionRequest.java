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

import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.util.Objects;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;

import org.jxmpp.jid.BareJid;

/**
 * A received {@link OpenPgpElement} that should be decrypted and/or verified by an {@link OpenPgpProvider}.
 *
 * @see OpenPgpProvider#decryptAndOrVerify(OpenPgpDecryptionRequest)
 * @since 4.6
 */
public final class OpenPgpDecryptionRequest {

    private final XMPPConnection connection;
    private final Message message;
    private final OpenPgpElement element;
    private final BareJid sender;
    private final BareJid ownJid;
    private final Object context;
    private final long receivedAt = System.nanoTime();

    /**
     * Create a request. This should be done when the element is received, see {@link #getSenderContact(OpenPgpStore)}.
     *
     * @param connection the connection on which the element was received, or <code>null</code> if no keys should be fetched.
     * @param message the stanza that contained the element, or <code>null</code> if it is not known.
     * @param element the element.
     * @param sender the JID of the sender of the stanza.
     * @param ownJid the JID of the account that received the element.
     * @param context an arbitrary object for the provider, or <code>null</code>. Smack only passes it on, and does not call any
     *         of its methods.
     */
    public OpenPgpDecryptionRequest(XMPPConnection connection, Message message, OpenPgpElement element, BareJid sender,
                    BareJid ownJid, Object context) {
        this.connection = connection;
        this.message = message;
        this.element = Objects.requireNonNull(element);
        this.sender = Objects.requireNonNull(sender);
        this.ownJid = Objects.requireNonNull(ownJid);
        this.context = context;
    }

    /**
     * Get the connection on which the element was received.
     *
     * @return the connection, or <code>null</code> if there is none.
     */
    public XMPPConnection getConnection() {
        return connection;
    }

    /**
     * Get the stanza that contained the element. It is not protected by OpenPGP.
     *
     * @return the stanza, or <code>null</code> if it is not known.
     */
    public Message getMessage() {
        return message;
    }

    /**
     * Get the element that should be decrypted and/or verified. Its content was not checked yet.
     *
     * @return the element.
     */
    public OpenPgpElement getElement() {
        return element;
    }

    /**
     * Get the JID of the sender of the stanza. Only the keys of this user must be used to verify the message.
     *
     * @return the bare JID of the sender.
     */
    public BareJid getSender() {
        return sender;
    }

    /**
     * Get the JID of the account that received the element.
     *
     * @return our bare JID.
     */
    public BareJid getOwnJid() {
        return ownJid;
    }

    /**
     * Get what the caller wants to tell the provider about this message. Smack only passes it on.
     *
     * @return the context, or <code>null</code> if there is none, for example because Smack and not the application
     *         created the request.
     */
    public Object getContext() {
        return context;
    }

    /**
     * Get the sender as a contact of the given store. This is intended for providers that use an {@link OpenPgpStore}.
     * <p>
     * {@link OpenPgpContact#updateKeys(XMPPConnection)} of the returned contact does nothing if an update of the keys was
     * started after this request was created. Otherwise a contact whose server responds slowly or not at all would be able to
     * send messages faster than they are processed. This only works if the store always returns the same instance for a contact.
     * </p>
     *
     * @param store the store with the keys of the sender.
     * @return the sender.
     */
    public OpenPgpContact getSenderContact(OpenPgpStore store) {
        return new OpenPgpMessageSender(store.getOpenPgpContact(sender), receivedAt);
    }
}
