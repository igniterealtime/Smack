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

import java.io.IOException;
import java.util.Collection;

import org.jivesoftware.smackx.ox.OpenPgpContact;
import org.jivesoftware.smackx.ox.OpenPgpDecryptionRequest;
import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpSelf;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.store.definition.OpenPgpStore;

import org.bouncycastle.openpgp.PGPException;
import org.pgpainless.encryption_signing.EncryptionResult;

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
     * Sign a {@link SigncryptElement} using our signing key and encrypt it for all {@code recipients} and ourselves.
     *
     * @param element {@link SigncryptElement} which contains a payload which will be transmitted.
     * @param self our own OpenPGP identity.
     * @param recipients recipients identities.
     *
     * @return signed and encrypted {@link SigncryptElement} as a {@link OpenPgpElement}, along with
     * {@link EncryptionResult} about the encryption/signatures.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    OpenPgpElementAndMetadata signAndEncrypt(SigncryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException;

    /**
     * Sign a {@link SignElement} using our signing key.
     * @param element {@link SignElement} which contains a payload.
     * @param self our OpenPGP identity.
     *
     * @return signed {@link SignElement} as {@link OpenPgpElement}, along with {@link EncryptionResult} about the
     * signatures.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    OpenPgpElementAndMetadata sign(SignElement element, OpenPgpSelf self)
            throws IOException, PGPException;

    /**
     * Encrypt a {@link CryptElement} for all {@code recipients} and ourselves.
     * @param element {@link CryptElement} which contains a payload which will be transmitted.
     * @param self our own OpenPGP identity.
     * @param recipients recipient identities.
     *
     * @return encrypted {@link CryptElement} as an {@link OpenPgpElement}, along with {@link EncryptionResult} about
     * the encryption.
     *
     * @throws IOException IO is dangerous
     * @throws PGPException PGP is brittle
     */
    OpenPgpElementAndMetadata encrypt(CryptElement element, OpenPgpSelf self, Collection<OpenPgpContact> recipients)
            throws IOException, PGPException;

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
     * an unchecked exception, and <code>null</code>, as a defect of the provider. Likewise, do not log what is caused by a
     * sender, except with a low level.
     * </p>
     *
     * @param request the message that should be decrypted and/or verified.
     * @return the decrypted message, never <code>null</code>.
     *
     * @throws OpenPgpException if the message can not be opened.
     */
    OpenPgpMessage decryptAndOrVerify(OpenPgpDecryptionRequest request) throws OpenPgpException;
}
