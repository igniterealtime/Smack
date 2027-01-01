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
package org.jivesoftware.smackx.ox.crypto;

import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smackx.ox.OpenPgpMessage;
import org.jivesoftware.smackx.ox.OpenPgpSignatureInfo;
import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;

import org.pgpainless.decryption_verification.MessageMetadata;
import org.pgpainless.decryption_verification.SignatureVerification;
import org.pgpainless.key.SubkeyIdentifier;

/**
 * An {@link OpenPgpMessage} that was decrypted and/or verified by the {@link PainlessOpenPgpProvider}.
 *
 * @since 4.6
 */
public final class PainlessOpenPgpMessage extends OpenPgpMessage {

    private final MessageMetadata metadata;

    PainlessOpenPgpMessage(byte[] content, State state, MessageMetadata metadata) {
        super(content, state, getSignatures(metadata));
        this.metadata = metadata;
    }

    @SuppressWarnings("JavaUtilDate")
    private static List<OpenPgpSignatureInfo> getSignatures(MessageMetadata metadata) {
        List<OpenPgpSignatureInfo> signatures = new ArrayList<>();
        for (SignatureVerification verification : metadata.getVerifiedSignatures()) {
            SubkeyIdentifier signingKey = verification.getSigningKey();
            signatures.add(new OpenPgpSignatureInfo(OpenPgpV4Fingerprint.fromBytes(signingKey.getCertificateFingerprint().getBytes()),
                            toV4FingerprintOrNull(signingKey.getComponentKeyFingerprint()),
                            verification.getSignature().getCreationTime().toInstant()));
        }
        return signatures;
    }

    private static OpenPgpV4Fingerprint toV4FingerprintOrNull(org.pgpainless.key.OpenPgpFingerprint fingerprint) {
        return fingerprint.getVersion() == 4 ? OpenPgpV4Fingerprint.fromBytes(fingerprint.getBytes()) : null;
    }

    /**
     * Get everything that PGPainless knows about the message, for example the signatures that were rejected, and the
     * algorithms.
     * <p>
     * The metadata contains the session key, which is sufficient to decrypt this message. Hence treat it like the content of
     * the message.
     * </p>
     * <p>
     * Note that {@link MessageMetadata#getRecipientKeyIds()} of PGPainless 2.0.5 throws an exception if the message was not
     * encrypted.
     * </p>
     *
     * @return the metadata.
     */
    public MessageMetadata getMetadata() {
        return metadata;
    }
}
