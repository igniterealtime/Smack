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

import java.time.Instant;

import org.jivesoftware.smack.util.Objects;

/**
 * A signature of an {@link OpenPgpMessage} which was verified with a key of the sender.
 *
 * @see OpenPgpMessage#getVerifiedSignatures()
 * @since 4.6
 */
public final class OpenPgpSignatureInfo {

    private final OpenPgpFingerprint certificateFingerprint;
    private final OpenPgpFingerprint signingKeyFingerprint;
    private final Instant creationTime;

    /**
     * Create the information about a verified signature.
     *
     * @param certificateFingerprint the fingerprint of the primary key of the certificate.
     * @param signingKeyFingerprint the fingerprint of the key that made the signature, or <code>null</code> if it
     *        is not known. It is the same as the one of the certificate if the signature was made by the primary key.
     * @param creationTime the time at which the signature was created according to the signer.
     */
    public OpenPgpSignatureInfo(OpenPgpFingerprint certificateFingerprint, OpenPgpFingerprint signingKeyFingerprint,
                    Instant creationTime) {
        this.certificateFingerprint = Objects.requireNonNull(certificateFingerprint);
        this.signingKeyFingerprint = signingKeyFingerprint;
        this.creationTime = Objects.requireNonNull(creationTime);
    }

    /**
     * Get the fingerprint of the primary key of the certificate. This is the one that identifies the key of a contact, for
     * example in {@link OpenPgpContact#getTrust(OpenPgpFingerprint)}.
     *
     * @return the fingerprint.
     */
    public OpenPgpFingerprint getCertificateFingerprint() {
        return certificateFingerprint;
    }

    /**
     * Get the fingerprint of the key that made the signature, which may be a subkey of the certificate.
     *
     * @return the fingerprint, or <code>null</code> if it is not known.
     */
    public OpenPgpFingerprint getSigningKeyFingerprint() {
        return signingKeyFingerprint;
    }

    /**
     * Get the time at which the signature was created. It was chosen by the signer.
     *
     * @return the creation time.
     */
    public Instant getCreationTime() {
        return creationTime;
    }
}
