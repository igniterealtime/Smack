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
import java.util.Set;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.OpenPgpMessageRejectedException.Reason;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.Jid;

/**
 * Opens and creates the messages of XEP-0373, one at a time, when the application asks for it.
 * <p>
 * This is the lower level of the API: there is no listener for stanzas, no queue, no thread and no store of keys. Everything that
 * is OpenPGP is done by the {@link OpenPgpProvider}, and everything that XEP-0373 requires besides that is done here. The methods
 * run in the thread of the caller, and block as long as the provider does. An instance has no state except for the provider, hence
 * it can be used by multiple threads at the same time.
 * </p>
 * <h2>Receiving messages</h2>
 * <p>
 * The application has to look for the {@link OpenPgpElement} in the received stanzas by itself. Then it has to:
 * </p>
 * <ul>
 * <li>Only open messages of the type {@link org.jivesoftware.smack.packet.Message.Type#chat} or
 * {@link org.jivesoftware.smack.packet.Message.Type#normal}, whose sender has an address with a localpart. Only users have OpenPGP
 * keys, and everything else, like the messages of a chat room, is not from the user that the address names.</li>
 * <li>Open the messages of a sender one after the other, in the order in which they were received.</li>
 * <li>Never answer a message of the type {@link org.jivesoftware.smack.packet.Message.Type#error}, and limit the number of answers
 * to messages that were rejected. Two clients that answer each other would never stop.</li>
 * <li>Send the same answer for all reasons, if there is one at all. Otherwise someone who intercepted a message can send it
 * again, and learns from the answer if we were able to decrypt it.</li>
 * <li>Check that the {@link OpenPgpContentElement#getTimestamp() timestamp} is plausible, or display it, see XEP-0373 § 3.2.</li>
 * </ul>
 * <p>
 * Nothing that comes from the content of a message is logged. Do not log it either, see {@link OpenPgpMessageRejectedException}.
 * </p>
 *
 * @see <a href="https://xmpp.org/extensions/xep-0373.html#exchange">
 *     XEP-0373: §3 Exchanging OpenPGP Encrypted and Signed Data</a>
 * @since 4.6
 */
public final class OpenPgpContentProcessor {

    private final OpenPgpProvider provider;

    /**
     * Create a processor.
     *
     * @param provider the provider that does everything that is OpenPGP.
     */
    public OpenPgpContentProcessor(OpenPgpProvider provider) {
        this.provider = Objects.requireNonNull(provider);
    }

    /**
     * Open a message that has to be encrypted, signed by the sender, and addressed to us.
     *
     * @param request the message.
     * @return the content of the message.
     * @throws OpenPgpMessageRejectedException if the message must not be used.
     */
    public OpenedContent<SigncryptElement> openSigncrypt(OpenPgpDecryptionRequest request)
                    throws OpenPgpMessageRejectedException {
        OpenPgpMessage message = askProvider(request);
        // Check this before anything else. Everybody is able to encrypt a message for us, hence the content of one that is only
        // encrypted must not even be parsed.
        if (message.getState() != OpenPgpMessage.State.signcrypt) {
            throw new OpenPgpMessageRejectedException(Reason.NOT_SIGNCRYPT, message, null);
        }
        return new OpenedContent<>((SigncryptElement) checkContent(request, message), message);
    }

    /**
     * Open a message of any kind. If it is signed, then it has to be signed by the sender, and addressed to us.
     * <p>
     * Beware that a {@link CryptElement} says nothing about who has written it, and nobody has checked its recipients. Use
     * {@link #openSigncrypt(OpenPgpDecryptionRequest)} if the message has to be from the sender.
     * </p>
     *
     * @param request the message. If it contains the stanza, then the recipient of the stanza also has to be among the signed
     *         recipients, and not only our own JID.
     * @return the content of the message.
     * @throws OpenPgpMessageRejectedException if the message must not be used.
     */
    public OpenedContent<OpenPgpContentElement> open(OpenPgpDecryptionRequest request)
                    throws OpenPgpMessageRejectedException {
        OpenPgpMessage message = askProvider(request);
        return new OpenedContent<>(checkContent(request, message), message);
    }

    private OpenPgpMessage askProvider(OpenPgpDecryptionRequest request) throws OpenPgpMessageRejectedException {
        OpenPgpMessage message;
        try {
            message = provider.decryptAndOrVerify(request);
        } catch (OpenPgpException e) {
            throw new OpenPgpMessageRejectedException(Reason.DECRYPTION_FAILED, null, e);
        } catch (RuntimeException e) {
            throw new OpenPgpMessageRejectedException(Reason.PROVIDER_ERROR, null, e);
        }
        if (message == null) {
            throw new OpenPgpMessageRejectedException(Reason.PROVIDER_ERROR, null, null);
        }
        return message;
    }

    private static OpenPgpContentElement checkContent(OpenPgpDecryptionRequest request, OpenPgpMessage message)
                    throws OpenPgpMessageRejectedException {
        // The provider only returns the signatures that were made by a key of the sender. Note that the state is also
        // signcrypt or sign if the message was signed by someone else. Check this first, so that the content is only parsed if
        // it is from the sender.
        boolean isSigned = message.getState() != OpenPgpMessage.State.crypt;
        if (isSigned && !message.isVerified()) {
            throw new OpenPgpMessageRejectedException(Reason.NOT_SIGNED_BY_SENDER, message, null);
        }

        OpenPgpContentElement contentElement;
        try {
            contentElement = message.getOpenPgpContentElement();
        } catch (OpenPgpMessage.ContentMismatchException e) {
            throw new OpenPgpMessageRejectedException(Reason.CONTENT_DOES_NOT_MATCH_STATE, message, e);
        } catch (XmlPullParserException | IOException e) {
            throw new OpenPgpMessageRejectedException(Reason.INVALID_CONTENT, message, e);
        }

        if (isSigned && !isAddressedToUs(request, contentElement)) {
            throw new OpenPgpMessageRejectedException(Reason.NOT_ADDRESSED_TO_US, message, null);
        }
        return contentElement;
    }

    /**
     * Check the recipients of a signed message as required by XEP-0373 § 3.2. Otherwise the recipient of a message could forward
     * it to someone else, who would believe to be the intended recipient (Surreptitious Forwarding).
     * <p>
     * The recipient of the stanza is not sufficient, as it is not protected. Hence our own JID also has to be among the signed
     * recipients.
     * </p>
     *
     * @param request the message.
     * @param contentElement the signed content element.
     * @return <code>true</code> if the message can be accepted.
     */
    private static boolean isAddressedToUs(OpenPgpDecryptionRequest request, OpenPgpContentElement contentElement) {
        Message stanza = request.getMessage();
        // A stanza without 'to' is addressed to our account, see RFC 6120 § 8.1.1.1.
        Jid outerTo = stanza != null ? stanza.getTo() : null;
        return contentElement.isAddressedTo(request.getOwnJid())
                        && (outerTo == null || contentElement.isAddressedTo(outerTo));
    }

    /**
     * Sign and encrypt an element. This neither creates a stanza nor sends anything, so an application can first encrypt several
     * messages, and then send either all of them or none.
     * <p>
     * XEP-0373 § 3.1 recommends a random padding, so that the size of the message does not tell the length of the content. Use
     * {@link SigncryptElement#toBytes()} to compute the length of a padding that makes all messages equally long.
     * </p>
     *
     * @param element the element. It is signed exactly as {@link SigncryptElement#toBytes()} returns it.
     * @param ownJid the JID of our account.
     * @param recipients the JIDs of the recipients for which the message is encrypted. All of them need to be among
     *         {@link SigncryptElement#getTo()}, as they would refuse the message otherwise.
     * @param context an arbitrary object for the provider, or <code>null</code>, see
     *         {@link OpenPgpEncryptionRequest#getContext()}.
     * @return the element for the stanza.
     * @throws OpenPgpException if the provider does not create the message. If the provider threw an unchecked exception, then
     *         only its type and stack trace are preserved, because its text could quote the content.
     * @throws IllegalArgumentException if the element is not addressed to one of the recipients.
     */
    public OpenPgpElement signAndEncrypt(SigncryptElement element, BareJid ownJid, Set<? extends BareJid> recipients,
                    Object context) throws OpenPgpException {
        OpenPgpEncryptionRequest request = new OpenPgpEncryptionRequest(element.toBytes(), ownJid, recipients, context);
        for (BareJid recipient : request.getRecipients()) {
            if (!element.isAddressedTo(recipient)) {
                throw new IllegalArgumentException("The element is not addressed to " + recipient);
            }
        }

        byte[] encrypted;
        try {
            encrypted = provider.signAndEncrypt(request);
        } catch (RuntimeException e) {
            OpenPgpException exception = new OpenPgpException("The OpenPgpProvider threw a " + e.getClass().getName());
            exception.setStackTrace(e.getStackTrace());
            throw exception;
        }
        if (encrypted == null || encrypted.length == 0) {
            throw new OpenPgpException("The OpenPgpProvider did not return a message");
        }
        return new OpenPgpElement(encrypted);
    }
}
