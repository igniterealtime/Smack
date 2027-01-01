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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Arrays;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public class OpenPgpFingerprintTest extends SmackTestSuite {

    private static final String HEX = "0123456789ABCDEF0123456789ABCDEF89ABCDEF";

    private static final class OtherFingerprint extends OpenPgpFingerprint {

        private static final long serialVersionUID = 1L;

        private final int version;

        private OtherFingerprint(String fingerprint, int version) {
            super(fingerprint, fingerprint.length() / 2);
            this.version = version;
        }

        @Override
        public int getVersion() {
            return version;
        }

        @Override
        public long getKeyId() {
            return 0;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        HEX,
        "0123456789abcdef0123456789abcdef89abcdef",
        "0123456789abcdef0123456789ABCDEF89ABCDEF",
    })
    public void fromStringTest(String string) {
        OpenPgpV4Fingerprint fingerprint = OpenPgpV4Fingerprint.from(string);
        assertEquals(HEX, fingerprint.toString());
        assertEquals(HEX.length(), fingerprint.length());
        assertEquals("89ABCDEF", fingerprint.subSequence(32, 40));
        assertEquals('F', fingerprint.charAt(39));
        assertEquals(OpenPgpV4Fingerprint.from(HEX), fingerprint);
        assertEquals(OpenPgpV4Fingerprint.from(HEX).hashCode(), fingerprint.hashCode());
        assertEquals(4, fingerprint.getVersion());
        assertEquals(0x89ABCDEF89ABCDEFL, fingerprint.getKeyId());
    }

    @Test
    public void bytesTest() {
        byte[] bytes = new byte[20];
        bytes[0] = (byte) 0xF0;
        bytes[1] = 0x0F;
        bytes[19] = (byte) 0xFF;
        OpenPgpV4Fingerprint fingerprint = OpenPgpV4Fingerprint.fromBytes(bytes);
        assertEquals("F00F0000000000000000000000000000000000FF", fingerprint.toString());
        assertArrayEquals(bytes, fingerprint.getBytes());

        fingerprint.getBytes()[0] = 0;
        assertArrayEquals(bytes, fingerprint.getBytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        // A key ID.
        "0123456789ABCDEF",
        "0123456789ABCDEF0123456789ABCDEF0123456X",
        "0123456789ABCDEF0123456789ABCDEF0123456\u0667",
        "0123 4567 89AB CDEF 0123  4567 89AB CDEF 0123 4567",
        // Could be the fingerprint of a version 5 or version 6 key.
        "0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF",
    })
    public void malformedFingerprintTest(String malformed) {
        assertThrows(IllegalArgumentException.class, () -> OpenPgpV4Fingerprint.from(malformed));
    }

    @Test
    public void wrongNumberOfBytesTest() {
        for (int length : Arrays.asList(0, 8, 16, 32)) {
            assertThrows(IllegalArgumentException.class, () -> OpenPgpV4Fingerprint.fromBytes(new byte[length]));
        }
    }

    @Test
    public void versionIsPartOfFingerprintTest() {
        String hex = HEX + HEX.substring(0, 24);
        OpenPgpFingerprint v5Fingerprint = new OtherFingerprint(hex, 5);
        OpenPgpFingerprint v6Fingerprint = new OtherFingerprint(hex, 6);
        assertEquals(v5Fingerprint.toString(), v6Fingerprint.toString());
        assertNotEquals(v5Fingerprint, v6Fingerprint);
        assertTrue(v5Fingerprint.compareTo(v6Fingerprint) < 0);
        assertTrue(v6Fingerprint.compareTo(v5Fingerprint) > 0);
        assertEquals(new OtherFingerprint(hex, 6), v6Fingerprint);
        assertEquals(0, new OtherFingerprint(hex, 6).compareTo(v6Fingerprint));
    }

    @Test
    public void orderTest() {
        OpenPgpV4Fingerprint fingerprint = OpenPgpV4Fingerprint.from(HEX);
        assertTrue(fingerprint.compareTo(OpenPgpV4Fingerprint.from(HEX.replace('0', '1'))) < 0);
        assertEquals(0, fingerprint.compareTo(OpenPgpV4Fingerprint.from(HEX)));
    }

    @Test
    public void isNotEqualToStringTest() {
        Object string = HEX;
        assertNotEquals(OpenPgpV4Fingerprint.from(HEX), string);
    }

    @Test
    public void serializationTest() throws IOException, ClassNotFoundException {
        OpenPgpV4Fingerprint fingerprint = OpenPgpV4Fingerprint.from(HEX);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream outputStream = new ObjectOutputStream(bytes)) {
            outputStream.writeObject(fingerprint);
        }
        try (ObjectInputStream inputStream = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertEquals(fingerprint, inputStream.readObject());
        }
    }
}
