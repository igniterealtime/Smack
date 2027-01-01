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
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.SmackXmlParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.SignElement;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests {@link OpenPgpMessage} and {@link OpenPgpSignatureInfo}.
 */
public class OpenPgpMessageTest extends SmackTestSuite {

    private static final OpenPgpV4Fingerprint FINGERPRINT = OpenPgpV4Fingerprint.from("0123456789ABCDEF0123456789ABCDEF01234567");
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
        OpenPgpV4Fingerprint subkey = OpenPgpV4Fingerprint.from("ABCDEF0123456789ABCDEF0123456789ABCDEF01");
        OpenPgpSignatureInfo signature = new OpenPgpSignatureInfo(FINGERPRINT, subkey, NOW);
        assertEquals(FINGERPRINT, signature.getCertificateFingerprint());
        assertEquals(subkey, signature.getSigningKeyFingerprint());
        assertEquals(NOW, signature.getCreationTime());

        assertNull(new OpenPgpSignatureInfo(FINGERPRINT, null, NOW).getSigningKeyFingerprint());
    }

    private static final String TO = "<to jid='bob@example.org'/>";
    private static final String TIME = "<time stamp='2026-01-01T00:00:00Z'/>";
    private static final String PAYLOAD = "<payload><body xmlns='jabber:client'>Hello</body></payload>";

    private static OpenPgpContentElement parse(byte[] content, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        OpenPgpMessage message = new OpenPgpMessage(content, OpenPgpMessage.State.sign, Collections.emptyList());
        SmackXmlParser.setXmlPullParserFactory(parserKind.factory);
        try {
            return message.getOpenPgpContentElement();
        } finally {
            SmackXmlParser.setXmlPullParserFactory(null);
        }
    }

    private static void assertIsInvalid(String content, SmackTestUtil.XmlPullParserKind parserKind) {
        Exception exception = assertThrows(Exception.class, () -> parse(content.getBytes(StandardCharsets.UTF_8), parserKind),
                        content);
        // Everything else would be considered to be a defect.
        assertTrue(exception instanceof XmlPullParserException || exception instanceof IOException, exception::toString);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void malformedUtf8Test(SmackTestUtil.XmlPullParserKind parserKind) throws XmlPullParserException, IOException {
        String xml = "<sign xmlns='urn:xmpp:openpgp:0'>" + TO + TIME + "<payload><body xmlns='jabber:client'>\u00e4</body>"
                        + "</payload></sign>";
        byte[] content = xml.getBytes(StandardCharsets.UTF_8);
        assertEquals("\u00e4", parse(content, parserKind).<Message.Body>getExtension(Message.Body.ELEMENT,
                        Message.Body.NAMESPACE).getMessage());

        // Only the first byte of the character.
        for (int i = 0; i < content.length; i++) {
            if (content[i] == (byte) 0xc3) {
                content[i + 1] = 'a';
            }
        }
        assertThrows(CharacterCodingException.class, () -> parse(content, parserKind));
        assertThrows(CharacterCodingException.class, () -> parse(xml.getBytes(StandardCharsets.ISO_8859_1), parserKind));

        // The constructor is called by the provider, which is not responsible for the content.
        OpenPgpMessage message = new OpenPgpMessage(content, OpenPgpMessage.State.sign, Collections.emptyList());
        assertArrayEquals(content, message.getContentBytes());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void onlyOneContentElementTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String valid = "<sign xmlns='urn:xmpp:openpgp:0'>" + TO + TIME + PAYLOAD + "</sign>";
        String prefixed = "<ox:sign xmlns:ox='urn:xmpp:openpgp:0'><ox:to jid='bob@example.org'/><ox:time stamp='2026-01-01T00:00:00Z'/>"
                        + "<!-- </ox:sign> --><ox:payload><![CDATA[</ox:sign>]]></ox:payload></ox:sign\n>";
        assertTrue(parse(prefixed.getBytes(StandardCharsets.UTF_8), parserKind) instanceof SignElement);
        for (String whitespace : new String[] { "", "\n", " \t\r\n " }) {
            assertTrue(parse((valid + whitespace).getBytes(StandardCharsets.UTF_8), parserKind) instanceof SignElement);
        }

        String[] trailing = {
            valid,
            "<foo/>",
            "foo",
            "\u0000",
            "&#32;",
            "<!-- foo -->",
            "\n<!-- foo -->\n",
            // Not every parser reports those.
            "<!-- foo",
            "<!-- </sign>",
            "<?foo </sign>",
            "<!DOCTYPE foo [",
            "<!DOCTYPE foo [ </sign>",
            "<!DOCTYPE foo>",
            "</sign>",
            "<![CDATA[foo",
            "<?foo bar?>",
            "<![CDATA[foo]]>",
            "<",
        };
        for (String garbage : trailing) {
            assertIsInvalid(valid + garbage, parserKind);
            assertIsInvalid(valid + "\n" + garbage, parserKind);
        }
        for (String invalid : new String[] { "", " ", "foo", "foo" + valid, valid.substring(0, valid.length() - 1), "<!--",
                        "<?foo", "<!DOCTYPE foo [", valid.replace(PAYLOAD, "<!-- "), valid.replace(PAYLOAD, "<![CDATA[") }) {
            assertIsInvalid(invalid, parserKind);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void repeatedAndMissingFieldsTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String rpad = "<rpad/>";
        String[][] fields = {
            { TIME, TIME, PAYLOAD },
            { TIME, PAYLOAD, "<time stamp='2020-01-01T00:00:00Z'/>" },
            { TIME, PAYLOAD, PAYLOAD },
            { TIME, "<payload/>", PAYLOAD },
            { TIME, PAYLOAD, "<payload/>" },
            { rpad, TIME, PAYLOAD, rpad },
            { TIME, PAYLOAD, "<rpad>abc</rpad>", "<rpad>def</rpad>" },
            { PAYLOAD },
            { TIME },
        };
        for (String[] invalid : fields) {
            assertIsInvalid("<sign xmlns='urn:xmpp:openpgp:0'>" + TO + String.join("", invalid) + "</sign>", parserKind);
        }

        // Several recipients are allowed, also if they are repeated.
        String valid = "<sign xmlns='urn:xmpp:openpgp:0'>" + TO + "<to jid='carol@example.org'/>" + TO + TIME + rpad + PAYLOAD
                        + "</sign>";
        assertEquals(2, parse(valid.getBytes(StandardCharsets.UTF_8), parserKind).getTo().size());
    }
}
