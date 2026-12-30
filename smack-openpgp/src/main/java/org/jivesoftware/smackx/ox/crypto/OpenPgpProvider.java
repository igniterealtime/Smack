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
package org.jivesoftware.smackx.ox.crypto;

import java.util.Collection;

import org.jivesoftware.smackx.ox.OpenPgpDecryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.listener.OpenPgpMessageFailedListener;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;

import org.jxmpp.jid.BareJid;

/**
 * Decrypts, verifies, signs and encrypts the messages of {@link OpenPgpManager}.
 * <p>
 * The provider decides which keys are used. It may keep them in an {@link OpenPgpStore}, like {@link PainlessOpenPgpProvider}, or
 * elsewhere, for example in another process.
 * </p>
 * <p>
 * The methods may block. They are invoked by multiple threads at the same time. {@link OpenPgpManager} passes the received
 * messages of a sender to the provider one after the other, in the order in which they were received. This does not apply to the
 * messages that are decrypted or sent by the application.
 * </p>
 * <p>
 * A provider that was replaced, see {@link OpenPgpManager#setOpenPgpProvider(OpenPgpProvider)}, is still used for the messages
 * that were received before.
 * </p>
 */
public interface OpenPgpProvider {

    /**
     * Return the {@link OpenPgpStore} in which this provider keeps the OpenPGP keys.
     * <p>
     * Without a store, the methods of {@link OpenPgpManager} that manage keys throw an {@link IllegalStateException}, and
     * changes of the keys of contacts are ignored. Hence a provider that wraps another one has to return its store.
     * </p>
     *
     * @return the store, or <code>null</code> if this provider keeps the keys elsewhere.
     */
    default OpenPgpStore getStore() {
        return null;
    }

    /**
     * Decrypt a received OpenPGP message and/or verify its signatures.
     * <p>
     * The {@link OpenPgpMessage#getState() state} of the returned message tells how it was protected. It is
     * {@link OpenPgpMessage.State#signcrypt} if the message is encrypted and there is a signature <em>inside</em> of the
     * encryption, no matter if this signature is valid. {@link OpenPgpManager} can not check this, hence implementations have
     * to refuse messages with a signature outside of the encryption, and messages that are encrypted more than once. Otherwise
     * everybody would be able to sign a message that someone else encrypted.
     * </p>
     * <p>
     * The {@link OpenPgpMessage#getVerifiedSignatures() verified signatures} of the returned message must only contain valid
     * signatures which were made by a key of {@link OpenPgpDecryptionRequest#getSender()}. This is a key with a User ID of this
     * address, see XEP-0373 § 3.2, unless the implementation has other means to ensure that the key belongs to the sender. If
     * there is no such signature, then return the message without one. The callers do not look at the keys.
     * </p>
     * <p>
     * Nobody has checked the {@link OpenPgpDecryptionRequest#getElement() element} before. In particular, it may not be valid
     * Base64. Only binary OpenPGP messages are valid, but not ones with an ASCII armor. Everything that can be caused by a sender
     * has to result in an {@link OpenPgpException}, or in a message without a verified signature. {@link OpenPgpManager} treats
     * an unchecked exception, and <code>null</code>, as a defect of the provider, see
     * {@link OpenPgpMessageFailedListener.Reason#PROVIDER_ERROR}. Likewise, do not log what is caused by a sender, except with a
     * low level.
     * </p>
     *
     * @param request the message that should be decrypted and/or verified.
     * @return the decrypted message, never <code>null</code>.
     *
     * @throws OpenPgpException if the message can not be opened.
     */
    OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException;

    /**
     * Sign the content of a message with our key, and encrypt it for the recipients.
     * <p>
     * The content has to be signed first, so that the signature is inside of the encryption. The result has to be a binary
     * OpenPGP message, without an ASCII armor. Do not compress the content, as its size would then tell something about it
     * despite of the random padding.
     * </p>
     * <p>
     * The provider chooses the keys of the recipients. Our own JID may be one of the recipients. It is up to the provider if a
     * message is also encrypted for our other keys if this is not the case. {@link PainlessOpenPgpProvider} always encrypts a
     * message for our signing key, too.
     * </p>
     *
     * @param signcryptContent the UTF-8 encoded XML representation of a {@link SigncryptElement}. It must be signed as it is.
     * @param ownJid the JID of our account.
     * @param recipients the JIDs of the recipients.
     * @return the element with the OpenPGP message, never <code>null</code>.
     *
     * @throws OpenPgpException if there is no key that can be used, or if the message can not be created. Its message should
     * tell the user what to do.
     */
    OpenPgpElement signAndEncrypt(byte[] signcryptContent, BareJid ownJid, Collection<? extends BareJid> recipients)
                    throws OpenPgpException;
}
