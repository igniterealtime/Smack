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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.text.ParseException;
import java.util.Date;

import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.PubkeyElement;
import org.jivesoftware.smackx.ox.exception.OpenPgpException;
import org.jivesoftware.smackx.ox.provider.PubkeyElementProvider;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.util.XmppDateTime;

public class PubkeyElementTest extends SmackTestSuite {

    @SuppressWarnings("UndefinedEquals")
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void providerTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws ParseException, XmlPullParserException, IOException, SmackParsingException {
        String base64EncodedOpenPgpPublicKey = "VGhpcyBpcyBqdXN0IGEgdGVzdA==";
        String pubkeyElement =
                "<pubkey xmlns='urn:xmpp:openpgp:0' date='2018-01-21T10:46:21.000+00:00'>" +
                "<data>" +
                base64EncodedOpenPgpPublicKey +
                "</data>" +
                "</pubkey>";

        Date date = XmppDateTime.parseXEP0082Date("2018-01-21T10:46:21.000+00:00");
        PubkeyElement element = new PubkeyElement(new PubkeyElement.PubkeyDataElement(base64EncodedOpenPgpPublicKey), date);

        assertXmlSimilar(pubkeyElement, element.toXML().toString());

        XmlPullParser parser = SmackTestUtil.getParserFor(pubkeyElement, parserKind);
        PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);

        assertEquals(element.getDate(), parsed.getDate());
        assertEquals(element.getDataElement().getB64Data(), parsed.getDataElement().getB64Data());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void indentedElementWithUnknownChildTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws ParseException, XmlPullParserException, IOException, SmackParsingException {
        String pubkeyElement =
                "<pubkey xmlns='urn:xmpp:openpgp:0'>\n" +
                "  <foo xmlns='urn:example:foo'><data>QkJC</data><data xmlns='urn:xmpp:openpgp:0'>Q0ND</data></foo>\n" +
                "  <data>QUFB</data>\n" +
                "  <data xmlns='urn:example:foo'>RERE</data>\n" +
                "</pubkey>";

        XmlPullParser parser = SmackTestUtil.getParserFor(pubkeyElement, parserKind);
        PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);

        assertEquals("QUFB", parsed.getDataElement().getB64Data());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void invalidDateIsIgnoredTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        for (String date : new String[] { "yesterday", "" }) {
            String pubkeyElement = "<pubkey xmlns='urn:xmpp:openpgp:0' date='" + date + "'><data>QUFB</data></pubkey>";

            XmlPullParser parser = SmackTestUtil.getParserFor(pubkeyElement, parserKind);
            PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);

            assertNull(parsed.getDate());
            assertEquals("QUFB", parsed.getDataElement().getB64Data());
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void contentIsEscapedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String content = "<foo/> & 'bar'";
        PubkeyElement element = new PubkeyElement(new PubkeyElement.PubkeyDataElement(content), null);

        XmlPullParser parser = SmackTestUtil.getParserFor(element.toXML().toString(), parserKind);
        PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);

        assertEquals(content, parsed.getDataElement().getB64Data());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void missingDataTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String[] pubkeyElements = {
                "<pubkey xmlns='urn:xmpp:openpgp:0'/>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data xmlns='urn:example:foo'>QUFB</data></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><foo><data>QUFB</data></foo></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data><foo/></data></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data>QUFB<foo>QUFB</foo>QUFB</data></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data><data>QUFB</data></data></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data><!-- foo -->QUFB<foo><data/></foo></data> <foo/></pubkey>",
        };
        for (String pubkeyElement : pubkeyElements) {
            XmlPullParser parser = SmackTestUtil.getParserFor(pubkeyElement, parserKind);
            PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);
            assertEquals("", parsed.getDataElement().getB64Data(), pubkeyElement);
        }
    }

    /**
     * The provider must not consume the elements after the one it parses.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the XML is invalid.
     * @throws IOException never.
     * @throws SmackParsingException if the element can not be parsed.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void missingDataDoesNotAffectFollowingElementsTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String[] contents = {
                "",
                "<data><foo/></data>",
                "<data>QUFB<foo><data>QUFB</data></foo>QUFB</data>",
        };
        for (String content : contents) {
            String xml = "<stream><pubkey xmlns='urn:xmpp:openpgp:0'>" + content
                            + "</pubkey><next><data>QUFB</data></next></stream>";

            XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
            parser.next();
            assertEquals("pubkey", parser.getName());
            int depth = parser.getDepth();
            PubkeyElement parsed = PubkeyElementProvider.INSTANCE.parse(parser);
            assertEquals("", parsed.getDataElement().getB64Data());

            assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
            assertEquals("pubkey", parser.getName());
            assertEquals(depth, parser.getDepth());
            assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
            assertEquals("next", parser.getName());
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void malformedXmlInDataTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String[] pubkeyElements = {
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data>QUFB</foo></pubkey>",
                "<pubkey xmlns='urn:xmpp:openpgp:0'><data>QUFB<foo></data></pubkey>",
        };
        for (String pubkeyElement : pubkeyElements) {
            XmlPullParser parser = SmackTestUtil.getParserFor(pubkeyElement, parserKind);
            Assertions.assertThrows(XmlPullParserException.class, () -> PubkeyElementProvider.INSTANCE.parse(parser), pubkeyElement);
        }
    }

    @Test
    public void pubKeyBytesTest() throws OpenPgpException {
        PubkeyElement.PubkeyDataElement dataElement = new PubkeyElement.PubkeyDataElement("QUFB");
        for (int i = 0; i < 2; i++) {
            byte[] pubKeyBytes = dataElement.getPubKeyBytes();
            assertArrayEquals(new byte[] { 'A', 'A', 'A' }, pubKeyBytes);
            pubKeyBytes[0] = 'B';
        }

        PubkeyElement.PubkeyDataElement invalid = new PubkeyElement.PubkeyDataElement("<QUFB>");
        assertThrows(OpenPgpException.class, invalid::getPubKeyBytes);
    }
}
