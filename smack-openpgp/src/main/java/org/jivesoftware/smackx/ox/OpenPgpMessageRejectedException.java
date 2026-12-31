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

import org.jivesoftware.smack.util.Objects;

import org.jivesoftware.smackx.ox.crypto.OpenPgpProvider;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;

/**
 * Thrown by {@link OpenPgpContentProcessor} if a received OpenPGP message must not be used.
 * <p>
 * The text of this exception only tells the reason, and nothing of the content. But the content is available with
 * {@link #getOpenPgpMessage()}, and the cause may quote it. Hence do not log this exception together with its cause.
 * </p>
 *
 * @since 4.6
 */
public final class OpenPgpMessageRejectedException extends Exception {

    private static final long serialVersionUID = 1L;

    /**
     * The reason why a message was rejected. Further reasons may be added in the future.
     */
    public enum Reason {

        /**
         * The {@link OpenPgpProvider} was not able or not willing to open the message. The cause is an {@link OpenPgpException}.
         */
        DECRYPTION_FAILED,

        /**
         * There is a defect in the {@link OpenPgpProvider}. It threw an unchecked exception, which is the cause, or it returned
         * <code>null</code>.
         */
        PROVIDER_ERROR,

        /**
         * The message is not both signed and encrypted. Only {@link OpenPgpContentProcessor#openSigncrypt} requires this.
         */
        NOT_SIGNCRYPT,

        /**
         * The message has a signature, but there is no valid one of the sender.
         */
        NOT_SIGNED_BY_SENDER,

        /**
         * The content of the message is not exactly one valid {@link OpenPgpContentElement}. The cause is the exception of the
         * parser.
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
    }

    private final Reason reason;
    private final transient OpenPgpMessage openPgpMessage;

    OpenPgpMessageRejectedException(Reason reason, OpenPgpMessage openPgpMessage, Exception cause) {
        super("The OpenPGP message was rejected: " + reason, cause);
        this.reason = Objects.requireNonNull(reason);
        this.openPgpMessage = openPgpMessage;
    }

    /**
     * Get the reason why the message was rejected.
     *
     * @return the reason.
     */
    public Reason getReason() {
        return reason;
    }

    /**
     * Get the message as far as it was opened.
     * <p>
     * It may be from anybody. Only if {@link OpenPgpMessage#isVerified()} returns <code>true</code>, it was signed by a key of
     * the sender. Otherwise do not parse, display, log or send its content.
     * </p>
     *
     * @return the message, or <code>null</code> if the reason is {@link Reason#DECRYPTION_FAILED} or
     *         {@link Reason#PROVIDER_ERROR}.
     */
    public OpenPgpMessage getOpenPgpMessage() {
        return openPgpMessage;
    }
}
