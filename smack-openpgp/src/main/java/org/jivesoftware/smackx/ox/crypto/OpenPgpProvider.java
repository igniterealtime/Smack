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

import org.jivesoftware.smackx.ox.OpenPgpDecryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpEncryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpFingerprint;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;

/**
 * Does everything that is OpenPGP: decrypts, verifies, signs and encrypts messages, and merges our public key. It is used by
 * {@link org.jivesoftware.smackx.ox.OpenPgpContentProcessor} and {@link org.jivesoftware.smackx.ox.OpenPgpKeyNodes}, and hence
 * also by <code>OpenPgpManager</code>, which is built on them.
 * <p>
 * The provider decides which keys are used. It may keep them in an {@link OpenPgpStore}, like
 * <code>PainlessOpenPgpProvider</code>, or elsewhere, for example in another process.
 * </p>
 * <p>
 * The context of a request is passed on from the caller, for example to tell the provider to which question a message is the
 * answer. It is <code>null</code> for all requests of <code>OpenPgpManager</code>.
 * </p>
 * <p>
 * The methods may block. They are invoked by multiple threads at the same time. <code>OpenPgpManager</code> passes the received
 * messages of a sender to the provider one after the other, in the order in which they were received. This does not apply to the
 * messages that are decrypted or sent by the application.
 * </p>
 * <p>
 * If the thread is interrupted while a method waits, and it can not do its task without waiting, then it has to set the interrupt
 * flag again and throw an {@link OpenPgpException}. Smack does not clear the flag.
 * </p>
 * <p>
 * A provider that was replaced, see <code>OpenPgpManager.setOpenPgpProvider()</code>, is still used for the messages
 * that were received before.
 * </p>
 */
public interface OpenPgpProvider {

    /**
     * Return the {@link OpenPgpStore} in which this provider keeps the OpenPGP keys.
     * <p>
     * Without a store, the methods of <code>OpenPgpManager</code> that manage keys throw an {@link IllegalStateException}, and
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
     * encryption, no matter if this signature is valid. Smack can not check this, hence implementations have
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
     * has to result in an {@link OpenPgpException}, or in a message without a verified signature. Smack treats
     * an unchecked exception, and <code>null</code>, as a defect of the provider, see
     * {@link org.jivesoftware.smackx.ox.OpenPgpMessageRejectedException.Reason#PROVIDER_ERROR}. Likewise, do not log what is caused by a sender, except with a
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
     * message is also encrypted for our other keys if this is not the case. <code>PainlessOpenPgpProvider</code> always encrypts a
     * message for our signing key, too.
     * </p>
     *
     * @param request the content, which must be signed as it is, and the JIDs of the recipients.
     * @return the binary OpenPGP message, without an ASCII armor, never <code>null</code>.
     *
     * @throws OpenPgpException if there is no key that can be used, or if the message can not be created. Its message should
     * tell the user what to do.
     */
    byte[] signAndEncrypt(OpenPgpEncryptionRequest request) throws OpenPgpException;

    /**
     * Combine our version of our own key with the published one, which another client of our account may have changed, for example
     * by revoking it.
     * <p>
     * Nobody has checked the published version. It was chosen by whoever is able to write to the PubSub nodes of our account,
     * which includes our server. If it is malformed, or if it is another key, then return <code>ownKey</code>.
     * </p>
     * <p>
     * If the published version already contains everything of ours, then return <code>publishedKey</code> as it is, and nothing is
     * published. Do not compare the bytes for this, because the order of the signatures may differ between two clients, which
     * would then replace the version of each other forever.
     * </p>
     * <p>
     * This default implementation returns <code>ownKey</code>. That is only right if nobody else changes the key. In particular, a
     * provider that wraps another one has to delegate this method.
     * </p>
     *
     * @param fingerprint the fingerprint of the key.
     * @param ownKey our version of the public key.
     * @param publishedKey the published version of the public key.
     * @return the version that has to be published, never <code>null</code>.
     *
     * @throws OpenPgpException if nothing should be published.
     */
    default byte[] mergeOwnKey(OpenPgpFingerprint fingerprint, byte[] ownKey, byte[] publishedKey) throws OpenPgpException {
        return ownKey;
    }
}
