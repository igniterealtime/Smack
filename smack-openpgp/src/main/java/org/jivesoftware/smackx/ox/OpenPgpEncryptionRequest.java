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

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.jivesoftware.smack.util.Objects;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.SigncryptElement;

import org.jxmpp.jid.BareJid;

/**
 * The content of a message that should be signed and encrypted by an {@link OpenPgpProvider}.
 *
 * @see OpenPgpProvider#signAndEncrypt(OpenPgpEncryptionRequest)
 * @since 4.6
 */
public final class OpenPgpEncryptionRequest {

    private final byte[] content;
    private final BareJid ownJid;
    private final Set<BareJid> recipients;
    private final Object context;

    /**
     * Create a request.
     *
     * @param content the UTF-8 encoded XML representation of a {@link SigncryptElement}, see
     *         {@link SigncryptElement#toBytes()}.
     * @param ownJid the JID of our account.
     * @param recipients the JIDs of the recipients.
     * @param context an arbitrary object for the provider, or <code>null</code>. Smack only passes it on, and does not call any
     *         of its methods.
     */
    public OpenPgpEncryptionRequest(byte[] content, BareJid ownJid, Set<? extends BareJid> recipients,
                    Object context) {
        this.content = content.clone();
        this.ownJid = Objects.requireNonNull(ownJid);
        Set<BareJid> recipientsCopy = new LinkedHashSet<>();
        for (BareJid recipient : recipients) {
            recipientsCopy.add(Objects.requireNonNull(recipient));
        }
        this.context = context;
        this.recipients = Collections.unmodifiableSet(recipientsCopy);
    }

    /**
     * Get what has to be signed, as it is: the UTF-8 encoded XML representation of a {@link SigncryptElement}.
     *
     * @return a copy of the content.
     */
    public byte[] getContent() {
        return content.clone();
    }

    /**
     * Get the JID of the account that sends the message.
     *
     * @return our bare JID.
     */
    public BareJid getOwnJid() {
        return ownJid;
    }

    /**
     * Get the JIDs of the recipients for which the message has to be encrypted. Our own JID may be one of them.
     *
     * @return an unmodifiable set of the bare JIDs of the recipients.
     */
    public Set<BareJid> getRecipients() {
        return recipients;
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
}
