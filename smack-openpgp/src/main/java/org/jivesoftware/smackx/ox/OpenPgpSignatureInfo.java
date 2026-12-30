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
import java.util.Locale;
import java.util.regex.Pattern;

import org.jivesoftware.smack.util.Objects;

/**
 * A signature of an {@link OpenPgpMessage} which was verified with a key of the sender.
 * <p>
 * Fingerprints are represented as strings, so that they do not depend on a particular OpenPGP implementation or version of
 * OpenPGP keys. The ones of version 4 keys have 40 hexadecimal digits, the ones of version 6 keys have 64.
 * </p>
 *
 * @see OpenPgpMessage#getVerifiedSignatures()
 * @since 4.6
 */
public final class OpenPgpSignatureInfo {

    private static final Pattern FINGERPRINT = Pattern.compile("[0-9A-F]{40}|[0-9A-F]{64}");

    private final String certificateFingerprint;
    private final String signingKeyFingerprint;
    private final Instant creationTime;

    /**
     * Create the information about a verified signature.
     *
     * @param certificateFingerprint the hexadecimal fingerprint of the primary key of the certificate.
     * @param signingKeyFingerprint the hexadecimal fingerprint of the key that made the signature, or <code>null</code> if it
     *        is not known. It is the same as the one of the certificate if the signature was made by the primary key.
     * @param creationTime the time at which the signature was created according to the signer.
     * @throws IllegalArgumentException if a fingerprint does not consist of 40 or 64 hexadecimal digits. In particular, key
     *         IDs are not accepted, as they do not identify a key reliably.
     */
    public OpenPgpSignatureInfo(String certificateFingerprint, String signingKeyFingerprint, Instant creationTime) {
        this.certificateFingerprint = normalize(Objects.requireNonNull(certificateFingerprint));
        this.signingKeyFingerprint = signingKeyFingerprint != null ? normalize(signingKeyFingerprint) : null;
        this.creationTime = Objects.requireNonNull(creationTime);
    }

    private static String normalize(String fingerprint) {
        String normalizedFingerprint = fingerprint.toUpperCase(Locale.US);
        if (!FINGERPRINT.matcher(normalizedFingerprint).matches()) {
            throw new IllegalArgumentException("Not a fingerprint of an OpenPGP key: " + fingerprint);
        }
        return normalizedFingerprint;
    }

    /**
     * Get the fingerprint of the primary key of the certificate. This is the one that identifies the key of a contact, for
     * example in {@link OpenPgpContact#getTrust(org.pgpainless.key.OpenPgpV4Fingerprint)}.
     *
     * @return the fingerprint in upper case hexadecimal digits.
     */
    public String getCertificateFingerprint() {
        return certificateFingerprint;
    }

    /**
     * Get the fingerprint of the key that made the signature, which may be a subkey of the certificate.
     *
     * @return the fingerprint in upper case hexadecimal digits, or <code>null</code> if it is not known.
     */
    public String getSigningKeyFingerprint() {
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
