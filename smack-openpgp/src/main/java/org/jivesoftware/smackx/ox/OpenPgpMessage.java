/*
 *
 * Copyright 2017 Florian Schmaus.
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
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.provider.OpenPgpContentElementProvider;

/**
 * This class embodies a decrypted and/or verified {@link OpenPgpElement}.
 * <br>
 * The content can be one of the following three {@link OpenPgpContentElement}s:
 * <br><br>
 * {@link SignElement}: The content is expected to be signed with the senders key, but unencrypted.<br>
 * {@link CryptElement}: The content is expected to be encrypted, but not signed.<br>
 * {@link SigncryptElement}: The content is expected to be signed with the senders key and encrypted.<br>
 * <br>
 * To determine, of which nature the content of the message is, use {@link #getState()}. You should utilize this
 * information to cast the return value of {@link #getOpenPgpContentElement()} correctly.
 * <br>
 * The state does not tell if a signature was verified. Use {@link #isVerified()} in order to check if the message is signed by
 * a key of the sender, and {@link #getVerifiedSignatures()} to get information about those signatures.
 * <p>
 * Instances of this class are immutable and can be used by multiple threads.
 * </p>
 */
public class OpenPgpMessage {

    public enum State {
        /**
         * Represents a {@link SigncryptElement}.
         */
        signcrypt,
        /**
         * Represents a {@link SignElement}.
         */
        sign,
        /**
         * Represents a {@link CryptElement}.
         */
        crypt,
    }

    /**
     * Thrown if the kind of the content element does not match the state of the message.
     */
    static final class ContentMismatchException extends XmlPullParserException {

        private static final long serialVersionUID = 1L;

        ContentMismatchException(OpenPgpContentElement contentElement, State state) {
            super("Found a " + contentElement.getClass().getSimpleName() + " in a message of state " + state);
        }
    }

    private final byte[] content;
    private final State state;
    private final List<OpenPgpSignatureInfo> verifiedSignatures;

    private OpenPgpContentElement openPgpContentElement;

    /**
     * Create a decrypted and/or verified message.
     *
     * @param content the UTF-8 encoded XML representation of the {@link OpenPgpContentElement}.
     * @param state how the message was protected. This does not tell if a signature was verified.
     * @param verifiedSignatures the signatures which are valid and were made by a key of the sender, may be empty.
     * @throws IllegalArgumentException if there is a signature although the message is only encrypted.
     */
    public OpenPgpMessage(byte[] content, State state, List<OpenPgpSignatureInfo> verifiedSignatures) {
        this.content = content.clone();
        this.state = Objects.requireNonNull(state);
        List<OpenPgpSignatureInfo> signatures = new ArrayList<>(verifiedSignatures.size());
        for (OpenPgpSignatureInfo signature : verifiedSignatures) {
            signatures.add(Objects.requireNonNull(signature));
        }
        this.verifiedSignatures = Collections.unmodifiableList(signatures);

        // Otherwise it would be possible that a message is verified, but its recipients are not checked.
        if (state == State.crypt && !signatures.isEmpty()) {
            throw new IllegalArgumentException("A message that is only encrypted has no signature");
        }
    }

    /**
     * Get the content of this message, which is the UTF-8 encoded XML representation of an {@link OpenPgpContentElement}.
     * Only if {@link #isVerified()} returns <code>true</code>, it is what the sender signed.
     *
     * @return a copy of the content.
     */
    public final byte[] getContentBytes() {
        return content.clone();
    }

    /**
     * Get the signatures which are valid and were made by a key of the sender. This does not mean that the key is trusted, see
     * {@link OpenPgpContact#distrust(OpenPgpFingerprint)}.
     *
     * @return an unmodifiable list of the signatures, empty if there is none.
     */
    public final List<OpenPgpSignatureInfo> getVerifiedSignatures() {
        return verifiedSignatures;
    }

    /**
     * Check if there is at least one valid signature which was made by a key of the sender.
     *
     * @return <code>true</code> if {@link #getVerifiedSignatures()} is not empty.
     */
    public final boolean isVerified() {
        return !verifiedSignatures.isEmpty();
    }

    /**
     * Return the decrypted {@link OpenPgpContentElement} of this message.
     * To determine, whether the element is a {@link SignElement}, {@link CryptElement} or {@link SigncryptElement},
     * please consult {@link #getState()}.
     * <p>
     * The content has to be valid UTF-8, and nothing may follow the element. The first invocation parses the content, for which the registered extension element providers are used. Hence first
     * check {@link #isVerified()} if the message has to be signed by the sender.
     * </p>
     *
     * @return {@link OpenPgpContentElement}
     * @throws XmlPullParserException if the parser encounters an error, or if the element does not match the state.
     * @throws IOException if the parser encounters an error, or if the content is not valid UTF-8.
     */
    public final synchronized OpenPgpContentElement getOpenPgpContentElement() throws XmlPullParserException, IOException {
        ensureOpenPgpContentElementSet();

        return openPgpContentElement;
    }

    private void ensureOpenPgpContentElementSet() throws XmlPullParserException, IOException {
        if (openPgpContentElement != null)
            return;

        OpenPgpContentElement openPgpContentElement = OpenPgpContentElementProvider.parseOpenPgpContentElement(
                        decodeUtf8(content));

        // Determine the state of the content element.
        if (openPgpContentElement instanceof SigncryptElement) {
            if (state != State.signcrypt) {
                throw new ContentMismatchException(openPgpContentElement, state);
            }
        } else if (openPgpContentElement instanceof SignElement) {
            if (state != State.sign) {
                throw new ContentMismatchException(openPgpContentElement, state);
            }
        } else if (openPgpContentElement instanceof CryptElement) {
            if (state != State.crypt) {
                throw new ContentMismatchException(openPgpContentElement, state);
            }
        }

        this.openPgpContentElement = openPgpContentElement;
    }

    private static String decodeUtf8(byte[] content) throws CharacterCodingException {
        // By default, malformed sequences are replaced. Then the content would no longer be what the sender signed.
        return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(content))
                        .toString();
    }

    /**
     * Return the state of the message. This value determines, whether the message was a {@link SignElement},
     * {@link CryptElement} or {@link SigncryptElement}.
     * <p>
     * The state only depends on whether the message is signed and encrypted. {@link #getOpenPgpContentElement()} checks if the
     * content matches the state.
     * </p>
     *
     * @return state of the message.
     */
    public final State getState() {
        return state;
    }
}
