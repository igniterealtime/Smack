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
package org.jivesoftware.smackx.ox.listener;

import org.jivesoftware.smack.packet.Message;

import org.jivesoftware.smackx.ox.OpenPgpManager;
import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

import org.jxmpp.jid.EntityBareJid;

/**
 * Listener that gets notified about received OpenPGP messages which are not accepted.
 * <p>
 * Once such a listener is registered, {@link OpenPgpManager} no longer logs those messages.
 * </p>
 *
 * @see OpenPgpManager#addOpenPgpMessageFailedListener(OpenPgpMessageFailedListener)
 * @since 4.6
 */
public interface OpenPgpMessageFailedListener {

    /**
     * A message was received that is not passed to the other listeners.
     * <p>
     * Everybody can cause this, and the address of the sender is only what the stanza claims. If
     * {@link OpenPgpMessage#isVerified()} returns <code>true</code>, then the content was signed by a key of the sender. This
     * does neither mean that the sender sent this stanza to us, see {@link Reason#NOT_ADDRESSED_TO_US}, nor that the message is
     * new. Otherwise the content may be a message of someone else. Then do not parse, display, log or send it. The same applies
     * to the cause, which may quote the content.
     * </p>
     * <p>
     * If the application answers such messages, then:
     * </p>
     * <ul>
     * <li>Send the same answer for all reasons. Otherwise someone who intercepted a message can send it again, and learns from the
     * answer if we were able to decrypt it. Note that the keys of the sender may be requested after a message was decrypted, hence
     * the server of the sender may get to know this nevertheless.</li>
     * <li>Send it to the address in {@link Message#getFrom()}. If this is a private message of a chat room, then
     * <code>sender</code> is the address of the room.</li>
     * <li>Limit the number of answers. Two clients that answer each other would never stop.</li>
     * </ul>
     * <p>
     * Messages without a sender, or whose sender has no localpart, are not reported. The same applies to messages that have
     * another type than normal and chat, and to stanzas that can not be parsed.
     * </p>
     * <p>
     * The messages of a sender are processed one after the other. Therefore, implementations must not wait for a further
     * message of the same sender.
     * </p>
     *
     * @param sender the JID of the user who sent the message, according to the stanza.
     * @param message the stanza that contained the OpenPGP message.
     * @param reason the reason why the message is not accepted.
     * @param openPgpMessage the decrypted message, or <code>null</code> if the reason is {@link Reason#NO_PROVIDER},
     *        {@link Reason#OWN_JID_UNKNOWN}, {@link Reason#DECRYPTION_FAILED} or {@link Reason#PROVIDER_ERROR}.
     * @param cause the exception that caused this, or <code>null</code> if there is none.
     */
    void openPgpMessageFailed(EntityBareJid sender, Message message, Reason reason, OpenPgpMessage openPgpMessage,
                    Exception cause);

    /**
     * The reason why a message is not accepted. Further reasons may be added in the future.
     */
    enum Reason {

        /**
         * There was no {@link OpenPgpProvider} when the message was received.
         */
        NO_PROVIDER,

        /**
         * Our own JID was not known when the message was received.
         */
        OWN_JID_UNKNOWN,

        /**
         * The {@link OpenPgpProvider} was not able to open the message. The cause is an {@link OpenPgpException}.
         * <p>
         * If the {@link org.jivesoftware.smackx.ox.crypto.PainlessOpenPgpProvider} is used, then this is also the reason if the
         * keys can not be read from the store, or if our key can not be unlocked.
         * </p>
         */
        DECRYPTION_FAILED,

        /**
         * There is a defect in the {@link OpenPgpProvider}. It threw an unchecked exception, which is the cause, or it returned
         * <code>null</code>.
         */
        PROVIDER_ERROR,

        /**
         * The message has a signature, but there is no valid one of the sender.
         */
        NOT_SIGNED_BY_SENDER,

        /**
         * The content of the message is not a valid {@link OpenPgpContentElement}. The cause is the exception of the parser.
         */
        INVALID_CONTENT,

        /**
         * The kind of the {@link OpenPgpContentElement} does not match the {@link OpenPgpMessage#getState() state} of the message.
         * For example, it claims to be signed, but the message has no signature.
         */
        CONTENT_DOES_NOT_MATCH_STATE,

        /**
         * The message is signed by the sender, but our own bare JID is not among the signed recipients, or the recipient of the
         * stanza is not. For example, someone may have forwarded a message to us that was sent to someone else.
         */
        NOT_ADDRESSED_TO_US,

        /**
         * The message is valid, but there is no listener for this kind of {@link OpenPgpContentElement}. A
         * {@link org.jivesoftware.smackx.ox.element.SigncryptElement} is never reported with this reason if there is an instance of
         * the {@link org.jivesoftware.smackx.ox_im.OXInstantMessagingManager} for the connection, even if it has no listener.
         */
        NO_LISTENER,
    }
}
