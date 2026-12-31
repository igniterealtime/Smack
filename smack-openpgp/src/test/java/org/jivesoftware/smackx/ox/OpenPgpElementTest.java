/*
 *
 * Copyright 2018 Paul Schaub.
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

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

import org.jivesoftware.smack.packet.ExtensionElement;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.TestUtils;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.chatstates.ChatState;
import org.jivesoftware.smackx.chatstates.packet.ChatStateExtension;
import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.provider.OpenPgpContentElementProvider;
import org.jivesoftware.smackx.ox.provider.OpenPgpElementProvider;
import org.jivesoftware.smackx.ox.provider.SignElementProvider;
import org.jivesoftware.smackx.ox.provider.SigncryptElementProvider;
import org.jivesoftware.smackx.receipts.DeliveryReceiptRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;
import org.jxmpp.stringprep.XmppStringprepException;

public class OpenPgpElementTest extends SmackTestSuite {

    private final Set<Jid> recipients;

    // 2014-07-10T15:06:00.000+00:00
    @SuppressWarnings("JavaUtilDate")
    private static final Date testDate = new Date(1405004760000L);

    public OpenPgpElementTest() throws XmppStringprepException {
        super();
        Set<Jid> jids = new HashSet<>();
        jids.add(JidCreate.bareFrom("alice@wonderland.lit"));
        jids.add(JidCreate.bareFrom("bob@builder.lit"));
        this.recipients = Collections.unmodifiableSet(jids);
    }

    @Test
    public void providerTest() throws Exception {
        String expected =
                "<openpgp xmlns='urn:xmpp:openpgp:0'>" +
                        "BASE64_OPENPGP_MESSAGE" +
                        "</openpgp>";

        OpenPgpElement element = new OpenPgpElement("BASE64_OPENPGP_MESSAGE");

        assertXmlSimilar(expected, element.toXML().toString());

        XmlPullParser parser = TestUtils.getParser(expected);
        OpenPgpElement parsed = OpenPgpElementProvider.TEST_INSTANCE.parse(parser);
        assertEquals(element.getEncryptedBase64MessageContent(), parsed.getEncryptedBase64MessageContent());
    }

    @Test
    public void simplifiedConstructorTest() {
        ArrayList<ExtensionElement> payload = new ArrayList<>();
        payload.add(new Message.Body("de", "Hallo Welt!"));
        CryptElement element = new CryptElement(recipients, payload);

        assertNotNull(element.getTimestamp());
    }

    @SuppressWarnings("UndefinedEquals")
    @Test
    public void signElementProviderTest() throws Exception {
        String expected =
                "<sign xmlns='urn:xmpp:openpgp:0'>" +
                        "<to jid='alice@wonderland.lit'/>" +
                        "<to jid='bob@builder.lit'/>" +
                        "<time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<payload>" +
                        "<body xmlns='jabber:client' xml:lang='en'>Hello World!</body>" +
                        "</payload>" +
                        "</sign>";

        List<ExtensionElement> payload = new ArrayList<>();
        payload.add(new Message.Body("en", "Hello World!"));
        SignElement element = new SignElement(recipients, testDate, payload);

        assertXmlSimilar(expected, element.toXML().toString());

        XmlPullParser parser = TestUtils.getParser(expected);
        SignElement parsed = (SignElement) OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);

        assertEquals(element.getTimestamp(), parsed.getTimestamp());
        assertEquals(element.getTo(), parsed.getTo());
        assertEquals(element.getExtensions(), parsed.getExtensions());
    }

    @SuppressWarnings("UndefinedEquals")
    @Test
    public void cryptElementProviderTest() throws Exception {
        String expected =
                "<crypt xmlns='urn:xmpp:openpgp:0'>" +
                        "<to jid='alice@wonderland.lit'/>" +
                        "<time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<payload>" +
                        "<body xmlns='jabber:client' xml:lang='en'>The cake is a lie.</body>" +
                        "</payload>" +
                        "<rpad>f0rm1l4n4-mT8y33j!Y%fRSrcd^ZE4Q7VDt1L%WEgR!kv</rpad>" +
                        "</crypt>";
        List<ExtensionElement> payload = new ArrayList<>();
        payload.add(new Message.Body("en", "The cake is a lie."));
        Set<Jid> to = new HashSet<>();
        to.add(JidCreate.bareFrom("alice@wonderland.lit"));
        CryptElement element = new CryptElement(to,
                "f0rm1l4n4-mT8y33j!Y%fRSrcd^ZE4Q7VDt1L%WEgR!kv",
                testDate,
                payload);

        assertXmlSimilar(expected, element.toXML().toString());

        XmlPullParser parser = TestUtils.getParser(expected);
        CryptElement parsed = (CryptElement) OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);

        assertEquals(element.getTimestamp(), parsed.getTimestamp());
        assertEquals(element.getTo(), parsed.getTo());
        assertEquals(element.getExtensions(), parsed.getExtensions());
    }

    @SuppressWarnings("UndefinedEquals")
    @Test
    public void signcryptElementProviderTest() throws Exception {
        String expected =
                "<signcrypt xmlns='urn:xmpp:openpgp:0'>" +
                        "<to jid='juliet@example.org'/>" +
                        "<time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<payload>" +
                        "<body xmlns='jabber:client' xml:lang='en'>This is a secret message.</body>" +
                        "</payload>" +
                        "<rpad>f0rm1l4n4-mT8y33j!Y%fRSrcd^ZE4Q7VDt1L%WEgR!kv</rpad>" +
                        "</signcrypt>";

        List<ExtensionElement> payload = new ArrayList<>();
        payload.add(new Message.Body("en", "This is a secret message."));
        Set<Jid> jids = new HashSet<>();
        jids.add(JidCreate.bareFrom("juliet@example.org"));
        SigncryptElement element = new SigncryptElement(jids,
                "f0rm1l4n4-mT8y33j!Y%fRSrcd^ZE4Q7VDt1L%WEgR!kv",
                testDate, payload);

        assertXmlSimilar(expected, element.toXML().toString());

        XmlPullParser parser = TestUtils.getParser(expected);
        SigncryptElement parsed = (SigncryptElement) OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);

        assertEquals(element.getTimestamp(), parsed.getTimestamp());
        assertEquals(element.getTo(), parsed.getTo());
        assertEquals(element.getExtensions(), parsed.getExtensions());
        assertEquals(payload.get(0), element.getExtension(Message.Body.NAMESPACE));
        assertEquals(payload.get(0), element.getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE));
    }

    @Test
    public void openPgpContentElementProvider_invalidElementTest() {
        String invalidElementXML = "<payload>" +
                "<body xmlns='jabber:client' xml:lang='en'>This is a secret message.</body>" +
                "</payload>";
        assertThrows(XmlPullParserException.class, () ->
        OpenPgpContentElementProvider.parseOpenPgpContentElement(invalidElementXML));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyPayloadElementsWithoutProviderTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("<sign xmlns='urn:xmpp:openpgp:0'>");
        sb.append("<to jid='alice@wonderland.lit'/>");
        sb.append("<to jid='bob@builder.lit'/>");
        sb.append("<time stamp='2014-07-10T15:06:00.000+00:00'/>");
        for (int i = 0; i < 1000; i++) {
            sb.append("<payload><unknown xmlns='urn:example:no-provider'/></payload>");
        }
        sb.append("<payload>");
        sb.append("<body xmlns='jabber:client' xml:lang='en'>Hello World!</body>");
        sb.append("</payload>");
        sb.append("</sign>");

        XmlPullParser parser = SmackTestUtil.getParserFor(sb.toString(), parserKind);

        SignElement parsed;
        int logRecordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(OpenPgpContentElementProvider.class, Level.INFO)) {
            parsed = (SignElement) OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);
            logRecordCount = counter.getCount();
        }

        // The sender chooses the number of elements, hence it must not determine the number of log records.
        assertEquals(0, logRecordCount);

        assertEquals(recipients, parsed.getTo());
        assertEquals(testDate, parsed.getTimestamp());
        assertEquals(1, parsed.getExtensions().size());
        assertNotNull(parsed.getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE));
    }

    private static final String BODY = "<body xmlns='jabber:client'>Hello World!</body>";
    private static final String UNKNOWN = "<unknown xmlns='urn:example:no-provider'/>";

    private static SigncryptElement parseSigncrypt(String children, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<signcrypt xmlns='urn:xmpp:openpgp:0'>" + children + "</signcrypt>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        return (SigncryptElement) OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);
    }

    private static SigncryptElement parsePayload(String payload, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        return parseSigncrypt("<to jid='juliet@example.org'/>" +
                        "<time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<rpad>foo</rpad>" +
                        "<payload>" + payload + "</payload>", parserKind);
    }

    private static String getBody(OpenPgpContentElement element) {
        Message.Body body = element.getExtension(Message.Body.ELEMENT, Message.Body.NAMESPACE);
        return body.getMessage();
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void unknownPayloadElementsAreSkippedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String unknownWithContent = "<unknown xmlns='urn:example:no-provider'>text<foo>bar</foo>text</unknown>";
        String unknownWithBody = "<unknown xmlns='urn:example:no-provider'>" +
                        "<body xmlns='jabber:client'>Nested</body></unknown>";
        String[] payloads = {
                UNKNOWN + BODY,
                BODY + UNKNOWN,
                UNKNOWN + UNKNOWN + BODY + UNKNOWN,
                unknownWithContent + BODY,
                BODY + unknownWithContent,
                unknownWithBody + BODY,
                BODY + unknownWithBody,
        };
        for (String payload : payloads) {
            SigncryptElement parsed = parsePayload(payload, parserKind);
            assertEquals(1, parsed.getExtensions().size(), payload);
            assertEquals("Hello World!", getBody(parsed), payload);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void fieldsAreOnlyReadFromDirectChildrenTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String fields = "<to xmlns='urn:xmpp:openpgp:0' jid='romeo@example.org'/>" +
                        "<time xmlns='urn:xmpp:openpgp:0' stamp='1999-01-01T00:00:00Z'/>" +
                        "<signcrypt xmlns='urn:xmpp:openpgp:0'/>" +
                        "<payload xmlns='urn:xmpp:openpgp:0'><body xmlns='jabber:client'>Nested</body></payload>";
        String unknownWithFields = "<unknown xmlns='urn:example:no-provider'>" + fields + "</unknown>";
        String foreignFields = "<to xmlns='urn:example:foo' jid='romeo@example.org'/>" +
                        "<time xmlns='urn:example:foo' stamp='1999-01-01T00:00:00Z'/>" +
                        "<payload xmlns='urn:example:foo'><body xmlns='jabber:client'>Nested</body></payload>";
        String properFields = "<to jid='juliet@example.org'/><time stamp='2014-07-10T15:06:00.000+00:00'/><rpad/>";

        SigncryptElement[] elements = {
                parsePayload(unknownWithFields + BODY, parserKind),
                parsePayload(BODY + unknownWithFields, parserKind),
                parsePayload(UNKNOWN + fields + BODY, parserKind),
                parseSigncrypt(properFields + unknownWithFields + "<payload>" + BODY + "</payload>", parserKind),
                parseSigncrypt(properFields + "<payload>" + BODY + "</payload>" + foreignFields, parserKind),
        };
        for (SigncryptElement parsed : elements) {
            assertEquals(Collections.singleton(JidCreate.bareFrom("juliet@example.org")), parsed.getTo());
            assertEquals(testDate, parsed.getTimestamp());
            assertEquals(1, parsed.getExtensions().size());
            assertEquals("Hello World!", getBody(parsed));
        }
    }

    /**
     * Gajim moves nearly all children of the message into the payload.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the XML is invalid.
     * @throws IOException never.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void gajimPayloadTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String reply = "<body xmlns='jabber:client'>&gt; Hello\nHi</body>" +
                        "<reply xmlns='urn:xmpp:reply:0' to='romeo@example.org' id='1'/>" +
                        "<fallback xmlns='urn:xmpp:fallback:0' for='urn:xmpp:reply:0'><body start='0' end='8'/></fallback>" +
                        "<request xmlns='urn:xmpp:receipts'/>" +
                        "<active xmlns='http://jabber.org/protocol/chatstates'/>" +
                        "<markable xmlns='urn:xmpp:chat-markers:0'/>";
        SigncryptElement parsed = parsePayload(reply, parserKind);
        assertEquals("> Hello\nHi", getBody(parsed));
        assertNotNull(parsed.getExtension(DeliveryReceiptRequest.ELEMENT, "urn:xmpp:receipts"));
        assertEquals(1, parsed.getExtensions("active", ChatStateExtension.NAMESPACE).size());
        assertEquals(1, parsed.getExtensions("markable", "urn:xmpp:chat-markers:0").size());

        String outOfBandUrl = "<body xmlns='jabber:client'>https://example.org/1</body>" +
                        "<x xmlns='jabber:x:oob'><url>https://example.org/1</url></x>" +
                        "<request xmlns='urn:xmpp:receipts'/>";
        parsed = parsePayload(outOfBandUrl, parserKind);
        assertEquals("https://example.org/1", getBody(parsed));
        assertNotNull(parsed.getExtension(DeliveryReceiptRequest.ELEMENT, "urn:xmpp:receipts"));

        String reaction = "<reactions xmlns='urn:xmpp:reactions:0' id='1'><reaction>+</reaction></reactions>" +
                        "<request xmlns='urn:xmpp:receipts'/>";
        parsed = parsePayload(reaction, parserKind);
        assertNotNull(parsed.getExtension(DeliveryReceiptRequest.ELEMENT, "urn:xmpp:receipts"));
    }

    /**
     * {@link ChatStateExtension} implements {@link XmlElement}, but not {@link ExtensionElement}.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the XML is invalid.
     * @throws IOException never.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void chatStateInPayloadTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        List<XmlElement> payload = Arrays.asList(new ChatStateExtension(ChatState.active),
                        new Message.Body(null, "Hello World!"));
        SigncryptElement element = new SigncryptElement(recipients, payload);

        XmlPullParser parser = SmackTestUtil.getParserFor(element.toXML().toString(), parserKind);
        OpenPgpContentElement parsed = OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);

        assertEquals(2, parsed.getExtensions().size());
        assertEquals("Hello World!", getBody(parsed));
        List<XmlElement> chatStates = parsed.getExtensions("active", ChatStateExtension.NAMESPACE);
        assertEquals(1, chatStates.size());
        assertInstanceOf(ChatStateExtension.class, chatStates.get(0));

        assertSame(chatStates.get(0), parsed.getExtension(ChatStateExtension.NAMESPACE));
        ChatStateExtension chatState = parsed.getExtension("active", ChatStateExtension.NAMESPACE);
        assertSame(chatStates.get(0), chatState);
        assertNull(parsed.getExtension("composing", ChatStateExtension.NAMESPACE));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void indentedContentElementTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        // The example of XEP-0373 § 3.1, and a comment.
        SigncryptElement parsed = parseSigncrypt("\n" +
                        "  <to jid='juliet@example.org'/>\n" +
                        "  <time stamp='2014-07-10T17:06:00+02:00'/>\n" +
                        "  <!-- comment -->\n" +
                        "  <rpad>\n" +
                        "    f0rm1l4n4-mT8y33j!Y%fRSrcd^ZE4Q7VDt1L%WEgR!kv\n" +
                        "  </rpad>\n" +
                        "  <payload>\n" +
                        "    <!-- comment -->\n" +
                        "    <body xmlns='jabber:client'>\n" +
                        "      This is a secret message.\n" +
                        "    </body>\n" +
                        "  </payload>\n", parserKind);

        assertEquals(Collections.singleton(JidCreate.bareFrom("juliet@example.org")), parsed.getTo());
        assertEquals(testDate, parsed.getTimestamp());
        assertEquals("This is a secret message.", getBody(parsed).trim());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void bodyInServerNamespaceTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        SigncryptElement parsed = parsePayload("<body xmlns='jabber:server'>Hello World!</body>", parserKind);
        assertEquals("Hello World!", getBody(parsed));

        parsed = parsePayload("<body xmlns='jabber:server' xml:lang='de'>Hallo Welt!</body>" + BODY, parserKind);
        List<XmlElement> bodies = parsed.getExtensions(Message.Body.ELEMENT, Message.Body.NAMESPACE);
        assertEquals(Arrays.asList(new Message.Body("de", "Hallo Welt!"), new Message.Body(null, "Hello World!")), bodies);

        // A body in the namespace of the content element is just an unknown element.
        parsed = parsePayload("<body>Hello World!</body>", parserKind);
        assertEquals(Collections.emptyList(), parsed.getExtensions());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void contentElementInForeignNamespaceTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<signcrypt xmlns='urn:example:foo' xmlns:ox='urn:xmpp:openpgp:0'>" +
                        "<ox:to jid='juliet@example.org'/>" +
                        "<ox:time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<ox:rpad/>" +
                        "<ox:payload>" + BODY + "</ox:payload>" +
                        "</signcrypt>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        assertThrows(XmlPullParserException.class,
                        () -> OpenPgpContentElementProvider.parseOpenPgpContentElement(parser));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void missingRequiredAttributeTest(SmackTestUtil.XmlPullParserKind parserKind) {
        String payload = "<rpad/><payload>" + BODY + "</payload>";
        String[] elements = {
                "<to/><time stamp='2014-07-10T15:06:00.000+00:00'/>" + payload,
                "<to jid=''/><time stamp='2014-07-10T15:06:00.000+00:00'/>" + payload,
                "<to jid='juliet@example.org'/><time/>" + payload,
                "<to jid='juliet@example.org'/><time stamp=''/>" + payload,
        };
        for (String element : elements) {
            XmlPullParserException exception = assertThrows(XmlPullParserException.class,
                            () -> parseSigncrypt(element, parserKind), element);
            assertInstanceOf(SmackParsingException.RequiredAttributeMissingException.class, exception.getCause(),
                            element);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void missingPaddingAndRecipientsTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String timeAndPayload = "<time stamp='2014-07-10T15:06:00.000+00:00'/><payload>" + BODY + "</payload>";
        String signcrypt = "<signcrypt xmlns='urn:xmpp:openpgp:0'><to jid='juliet@example.org'/>" + timeAndPayload
                        + "</signcrypt>";
        String crypt = "<crypt xmlns='urn:xmpp:openpgp:0'>" + timeAndPayload + "</crypt>";

        for (String xml : new String[] { signcrypt, crypt }) {
            XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
            OpenPgpContentElement parsed = OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);
            assertEquals("Hello World!", getBody(parsed));
            assertXmlSimilar(xml, parsed.toXML().toString());
            assertEquals(xml.equals(crypt), parsed.getTo().isEmpty());
        }

        // The recipients are only optional in <crypt/>.
        assertThrows(XmlPullParserException.class, () -> parseSigncrypt(timeAndPayload, parserKind));
    }

    @Test
    public void elementsWithoutRecipientsTest() {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "Hello World!"));

        assertEquals(Collections.emptySet(), new CryptElement(null, payload).getTo());
        assertEquals(Collections.emptySet(), new CryptElement(Collections.emptySet(), null, testDate, payload).getTo());

        assertThrows(IllegalArgumentException.class, () -> new SigncryptElement(Collections.emptySet(), payload));
        assertThrows(IllegalArgumentException.class,
                        () -> new SigncryptElement(Collections.emptySet(), null, testDate, payload));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void paddingInSignElementTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<sign xmlns='urn:xmpp:openpgp:0'>" +
                        "<to jid='juliet@example.org'/>" +
                        "<time stamp='2014-07-10T15:06:00.000+00:00'/>" +
                        "<rpad>foo</rpad>" +
                        "<payload>" + BODY + "</payload>" +
                        "</sign>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);

        // XEP-0373 allows the padding in <sign/>, hence there is nothing to warn about.
        try (LogRecordCounter signCounter = LogRecordCounter.attachTo(SignElementProvider.class, Level.INFO);
                        LogRecordCounter signcryptCounter = LogRecordCounter.attachTo(SigncryptElementProvider.class,
                                        Level.INFO)) {
            OpenPgpContentElement parsed = OpenPgpContentElementProvider.parseOpenPgpContentElement(parser);
            assertEquals("Hello World!", getBody(parsed));
            assertEquals(0, signCounter.getCount());
            assertEquals(0, signcryptCounter.getCount());
        }
    }

    /**
     * An element which was received may be sent again, for example by a gateway.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the XML is invalid.
     * @throws IOException never.
     * @throws SmackParsingException if an element is invalid.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void contentIsEscapedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String content = "AAAA</openpgp></message><message><body>foo & bar</body></message>";
        String received = "<openpgp xmlns='urn:xmpp:openpgp:0'>" +
                        "AAAA&lt;/openpgp&gt;&lt;/message&gt;&lt;message&gt;&lt;body&gt;foo &amp; bar&lt;/body&gt;&lt;/message&gt;" +
                        "</openpgp>";
        XmlPullParser parser = SmackTestUtil.getParserFor(received, parserKind);
        OpenPgpElement element = OpenPgpElementProvider.TEST_INSTANCE.parse(parser);
        assertEquals(content, element.getEncryptedBase64MessageContent());

        Message message = StanzaBuilder.buildMessage().addExtension(element).build();
        parser = SmackTestUtil.getParserFor("<stream>" + message.toXML() + "</stream>", parserKind);
        parser.next();
        Message parsed = PacketParserUtils.parseMessage(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
        assertEquals(content, OpenPgpElement.fromStanza(parsed).getEncryptedBase64MessageContent());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertEquals("stream", parser.getName());
    }

    @Test
    public void openPgpMessageBytesTest() throws OpenPgpException, IOException {
        byte[] openPgpMessage = { (byte) 0xff, 0, 1, 2 };
        OpenPgpElement element = new OpenPgpElement(openPgpMessage);
        assertEquals("/wABAg==", element.getEncryptedBase64MessageContent());
        assertArrayEquals(openPgpMessage, element.getOpenPgpMessageBytes());
        try (InputStream inputStream = element.toInputStream()) {
            assertArrayEquals(openPgpMessage, inputStream.readAllBytes());
        }

        // Some clients insert line breaks.
        assertArrayEquals(openPgpMessage, new OpenPgpElement("\n/wAB\n Ag==\n").getOpenPgpMessageBytes());

        assertThrows(IllegalArgumentException.class, () -> new OpenPgpElement(new byte[0]));
    }

    @Test
    public void invalidBase64Test() {
        for (String invalid : new String[] { "-----BEGIN PGP MESSAGE-----", "AAAA=A", "\u00e4" }) {
            OpenPgpElement element = new OpenPgpElement(invalid);
            assertThrows(OpenPgpException.class, element::getOpenPgpMessageBytes, invalid);
            assertThrows(OpenPgpException.class, element::toInputStream, invalid);
        }
    }

    @Test
    public void contentToBytesTest() throws IOException {
        List<ExtensionElement> payload = Collections.singletonList(new Message.Body(null, "\u00e4\ud83d\ude00"));
        SigncryptElement element = new SigncryptElement(recipients, "a", testDate, payload);
        byte[] bytes = element.toBytes();
        assertEquals(element.toXML().toString(), new String(bytes, StandardCharsets.UTF_8));
        assertArrayEquals(bytes, element.toBytes());
        try (InputStream inputStream = element.toInputStream()) {
            assertArrayEquals(bytes, inputStream.readAllBytes());
        }

        // Every further character of the padding makes the content one byte longer. This does not apply to an empty one.
        assertEquals(bytes.length + 9, new SigncryptElement(recipients, "aaaaaaaaaa", testDate, payload).toBytes().length);
        assertEquals(bytes.length - 7, new SigncryptElement(recipients, "", testDate, payload).toBytes().length);
    }
}
