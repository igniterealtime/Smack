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

import java.io.Serializable;
import java.util.Locale;

import org.jivesoftware.smack.util.Objects;

/**
 * The fingerprint of an OpenPGP key. There is a subclass for every supported version of OpenPGP keys.
 * <p>
 * This type does not depend on a particular OpenPGP implementation. The string representation consists of upper case
 * hexadecimal digits without spaces. It does not tell the version of the key, as, for example, the fingerprints of version 5
 * and version 6 keys have the same length. Hence there is no method that creates a fingerprint of any version from a string, and
 * fingerprints of different versions are never equal.
 * </p>
 *
 * @see OpenPgpV4Fingerprint
 * @since 4.6
 */
public abstract class OpenPgpFingerprint implements CharSequence, Comparable<OpenPgpFingerprint>, Serializable {

    private static final long serialVersionUID = 1L;

    private final String fingerprint;

    /**
     * Create a fingerprint.
     *
     * @param fingerprint the hexadecimal fingerprint, in upper or lower case digits.
     * @param length the number of bytes that a fingerprint of this version has.
     * @throws IllegalArgumentException if the fingerprint does not consist of the hexadecimal digits of that many bytes.
     */
    protected OpenPgpFingerprint(String fingerprint, int length) {
        if (Objects.requireNonNull(fingerprint).length() != 2 * length || !consistsOfHexDigits(fingerprint)) {
            throw new IllegalArgumentException("Not a fingerprint of " + length + " bytes: '" + fingerprint + "'");
        }
        this.fingerprint = fingerprint.toUpperCase(Locale.US);
    }

    private static boolean consistsOfHexDigits(String string) {
        // Do not use Character.digit(), which also accepts digits that are not part of ASCII.
        return string.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f'));
    }

    /**
     * Encode the bytes of a fingerprint as hexadecimal digits.
     *
     * @param bytes the bytes.
     * @return the hexadecimal digits.
     */
    protected static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(2 * bytes.length);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * Get the version of the keys that have this kind of fingerprint.
     *
     * @return the version of the key.
     */
    public abstract int getVersion();

    /**
     * Get the ID of the key, which is a part of the fingerprint. Beware that it does not identify a key reliably, because it is
     * possible to create another key with the same ID.
     *
     * @return the key ID.
     */
    public abstract long getKeyId();

    /**
     * Get the bytes of the fingerprint.
     *
     * @return a new array with the bytes.
     */
    public final byte[] getBytes() {
        byte[] bytes = new byte[fingerprint.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(fingerprint.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    @Override
    public final int length() {
        return fingerprint.length();
    }

    @Override
    public final char charAt(int index) {
        return fingerprint.charAt(index);
    }

    @Override
    public final CharSequence subSequence(int start, int end) {
        return fingerprint.subSequence(start, end);
    }

    /**
     * Get the fingerprint as upper case hexadecimal digits without spaces.
     *
     * @return the hexadecimal fingerprint.
     */
    @Override
    public final String toString() {
        return fingerprint;
    }

    @Override
    public final int hashCode() {
        return 31 * getVersion() + fingerprint.hashCode();
    }

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof OpenPgpFingerprint)) {
            return false;
        }
        OpenPgpFingerprint otherFingerprint = (OpenPgpFingerprint) other;
        return getVersion() == otherFingerprint.getVersion() && fingerprint.equals(otherFingerprint.fingerprint);
    }

    @Override
    public final int compareTo(OpenPgpFingerprint other) {
        int result = Integer.compare(getVersion(), other.getVersion());
        return result != 0 ? result : fingerprint.compareTo(other.fingerprint);
    }
}
