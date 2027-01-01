/*
 *
 * Copyright 2027 Florian Schmaus.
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

import java.nio.ByteBuffer;

/**
 * The fingerprint of a version 4 OpenPGP key, which consists of 20 bytes. These are the only keys that XEP-0373 supports.
 *
 * @see <a href="https://www.rfc-editor.org/rfc/rfc9580.html#name-key-ids-and-fingerprints">RFC 9580 § 5.5.4 Key IDs and
 *      Fingerprints</a>
 * @since 4.6
 */
public final class OpenPgpV4Fingerprint extends OpenPgpFingerprint {

    private static final long serialVersionUID = 1L;

    private static final int LENGTH = 20;

    private OpenPgpV4Fingerprint(String fingerprint) {
        super(fingerprint, LENGTH);
    }

    /**
     * Create a fingerprint from hexadecimal digits.
     *
     * @param fingerprint the hexadecimal fingerprint without spaces, in upper or lower case digits.
     * @return the fingerprint.
     * @throws IllegalArgumentException if the fingerprint does not consist of 40 hexadecimal digits, for example because it is
     *         a key ID.
     */
    public static OpenPgpV4Fingerprint from(String fingerprint) {
        return new OpenPgpV4Fingerprint(fingerprint);
    }

    /**
     * Create a fingerprint from its bytes, for example from the ones returned by <code>PGPPublicKey.getFingerprint()</code> of
     * Bouncy Castle.
     *
     * @param fingerprint the bytes of the fingerprint.
     * @return the fingerprint.
     * @throws IllegalArgumentException if there are not exactly 20 bytes, for example because the key has another version.
     */
    public static OpenPgpV4Fingerprint fromBytes(byte[] fingerprint) {
        return new OpenPgpV4Fingerprint(toHex(fingerprint));
    }

    @Override
    public int getVersion() {
        return 4;
    }

    @Override
    public long getKeyId() {
        return ByteBuffer.wrap(getBytes()).getLong(LENGTH - Long.BYTES);
    }
}
