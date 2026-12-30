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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.SignElement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests {@link OpenPgpMessage} and {@link OpenPgpSignatureInfo}.
 */
public class OpenPgpMessageTest extends SmackTestSuite {

    private static final String FINGERPRINT = "0123456789abcdef0123456789ABCDEF01234567";
    private static final Instant NOW = Instant.ofEpochSecond(1767225600);

    private static final String SIGN = "<sign xmlns='urn:xmpp:openpgp:0'><to jid='bob@example.org'/>"
                    + "<time stamp='2026-01-01T00:00:00Z'/><payload/></sign>";

    @Test
    public void argumentsAreCopiedTest() throws XmlPullParserException, IOException {
        byte[] content = SIGN.getBytes(StandardCharsets.UTF_8);
        List<OpenPgpSignatureInfo> signatures = new ArrayList<>();
        signatures.add(new OpenPgpSignatureInfo(FINGERPRINT, null, NOW));
        OpenPgpMessage message = new OpenPgpMessage(content, OpenPgpMessage.State.sign, signatures);

        content[0] = 'x';
        signatures.clear();
        message.getContentBytes()[0] = 'x';

        assertArrayEquals(SIGN.getBytes(StandardCharsets.UTF_8), message.getContentBytes());
        assertEquals(1, message.getVerifiedSignatures().size());
        assertThrows(UnsupportedOperationException.class, () -> message.getVerifiedSignatures().clear());
        assertTrue(message.isVerified());
        assertTrue(message.getOpenPgpContentElement() instanceof SignElement);
        assertSame(message.getOpenPgpContentElement(), message.getOpenPgpContentElement());
    }

    @Test
    public void bareJidsOfRecipientsAreComparedTest() throws XmlPullParserException, IOException {
        for (String recipient : Arrays.asList("bob@example.org", "bob@example.org/resource")) {
            byte[] content = SIGN.replace("bob@example.org", recipient).getBytes(StandardCharsets.UTF_8);
            OpenPgpContentElement contentElement = new OpenPgpMessage(content, OpenPgpMessage.State.sign,
                            Collections.emptyList()).getOpenPgpContentElement();
            assertTrue(contentElement.isAddressedTo(JidCreate.from("bob@example.org")));
            assertTrue(contentElement.isAddressedTo(JidCreate.from("bob@example.org/other")));
            assertFalse(contentElement.isAddressedTo(JidCreate.from("carol@example.org")));
            assertFalse(contentElement.isAddressedTo(JidCreate.from("example.org")));
        }
    }

    @Test
    public void stateDoesNotTellIfMessageIsVerifiedTest() {
        OpenPgpMessage message = new OpenPgpMessage(new byte[0], OpenPgpMessage.State.signcrypt, Collections.emptyList());
        assertEquals(OpenPgpMessage.State.signcrypt, message.getState());
        assertFalse(message.isVerified());
    }

    @Test
    public void onlyEncryptedMessageHasNoSignatureTest() {
        List<OpenPgpSignatureInfo> signatures = Collections.singletonList(
                        new OpenPgpSignatureInfo(FINGERPRINT, null, NOW));
        assertThrows(IllegalArgumentException.class,
                        () -> new OpenPgpMessage(new byte[0], OpenPgpMessage.State.crypt, signatures));
    }

    @Test
    public void signatureInfoTest() {
        String subkey = "ABCDEF0123456789abcdef0123456789ABCDEF0123456789abcdef0123456789";
        OpenPgpSignatureInfo signature = new OpenPgpSignatureInfo(FINGERPRINT, subkey, NOW);
        assertEquals("0123456789ABCDEF0123456789ABCDEF01234567", signature.getCertificateFingerprint());
        assertEquals("ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789", signature.getSigningKeyFingerprint());
        assertEquals(NOW, signature.getCreationTime());

        assertNull(new OpenPgpSignatureInfo(FINGERPRINT, null, NOW).getSigningKeyFingerprint());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        // A key ID.
        "0123456789ABCDEF",
        "0123456789ABCDEF0123456789ABCDEF0123456X",
        "0123 4567 89AB CDEF 0123  4567 89AB CDEF 0123 4567",
    })
    public void malformedFingerprintTest(String malformed) {
        assertThrows(IllegalArgumentException.class, () -> new OpenPgpSignatureInfo(malformed, null, NOW));
        assertThrows(IllegalArgumentException.class, () -> new OpenPgpSignatureInfo(FINGERPRINT, malformed, NOW));
    }
}
