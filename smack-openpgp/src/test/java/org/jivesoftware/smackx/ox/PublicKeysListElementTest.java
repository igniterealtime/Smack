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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.text.ParseException;
import java.util.Collections;
import java.util.Date;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.TestUtils;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.PublicKeysListElement;
import org.jivesoftware.smackx.ox.provider.PublicKeysListElementProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.util.XmppDateTime;
import org.pgpainless.key.OpenPgpV4Fingerprint;

public class PublicKeysListElementTest extends SmackTestSuite {

    private static final String FINGERPRINT = "1357B01865B2503C18453D208CAC2A9678548E35";
    private static final String OTHER_FINGERPRINT = "67819B343B2AB70DED9320872C6464AF2A8E4C02";
    private static final String DATE = "2018-03-01T15:26:12.000+00:00";
    private static final String GOOD_ENTRY = "<pubkey-metadata v4-fingerprint='" + FINGERPRINT + "' date='" + DATE + "'/>";

    private static final String[] MALFORMED_ENTRIES = {
            "<pubkey-metadata v4-fingerprint='1357B018' date='" + DATE + "'/>",
            "<pubkey-metadata v4-fingerprint='" + FINGERPRINT + "1357B01865B2503C18453D20' date='" + DATE + "'/>",
            "<pubkey-metadata v4-fingerprint='' date='" + DATE + "'/>",
            "<pubkey-metadata date='" + DATE + "'/>",
            "<pubkey-metadata v4-fingerprint='" + OTHER_FINGERPRINT + "'/>",
            "<pubkey-metadata v4-fingerprint='" + OTHER_FINGERPRINT + "' date=''/>",
            "<pubkey-metadata v4-fingerprint='" + OTHER_FINGERPRINT + "' date='yesterday'/>",
            "<pubkey-metadata xmlns='urn:example:foo' v4-fingerprint='" + OTHER_FINGERPRINT + "' date='" + DATE + "'/>",
            "<foo><pubkey-metadata v4-fingerprint='" + OTHER_FINGERPRINT + "' date='" + DATE + "'/></foo>",
            "<public-keys-list xmlns='urn:example:foo'/>",
            "<public-keys-list/>",
            "text",
    };

    private static String list(String entries) {
        return "<public-keys-list xmlns='urn:xmpp:openpgp:0'>" + entries + "</public-keys-list>";
    }

    private static PublicKeysListElement parse(String entries, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        XmlPullParser parser = SmackTestUtil.getParserFor(list(entries), parserKind);
        return PublicKeysListElementProvider.TEST_INSTANCE.parse(parser);
    }

    @Test
    public void providerTest() throws Exception {
        String expected =
                "<public-keys-list xmlns='urn:xmpp:openpgp:0'>" +
                        "<pubkey-metadata " +
                        "v4-fingerprint='1357B01865B2503C18453D208CAC2A9678548E35' " +
                        "date='2018-03-01T15:26:12.000+00:00'" +
                        "/>" +
                        "<pubkey-metadata " +
                        "v4-fingerprint='67819B343B2AB70DED9320872C6464AF2A8E4C02' " +
                        "date='1953-05-16T12:00:00.000+00:00'" +
                        "/>" +
                        "</public-keys-list>";

        Date date1 = XmppDateTime.parseDate("2018-03-01T15:26:12.000+00:00");
        Date date2 = XmppDateTime.parseDate("1953-05-16T12:00:00.000+00:00");
        PublicKeysListElement.PubkeyMetadataElement child1 =
                new PublicKeysListElement.PubkeyMetadataElement(
                        new OpenPgpV4Fingerprint("1357B01865B2503C18453D208CAC2A9678548E35"), date1);
        PublicKeysListElement.PubkeyMetadataElement child2 =
                new PublicKeysListElement.PubkeyMetadataElement(
                        new OpenPgpV4Fingerprint("67819B343B2AB70DED9320872C6464AF2A8E4C02"), date2);

        PublicKeysListElement element = PublicKeysListElement.builder()
                .addMetadata(child1)
                .addMetadata(child2)
                .build();

        assertXmlSimilar(expected, element.toXML().toString());

        XmlPullParser parser = TestUtils.getParser(expected);
        PublicKeysListElement parsed = PublicKeysListElementProvider.TEST_INSTANCE.parse(parser);

        assertEquals(element.getMetadata(), parsed.getMetadata());
    }

    @Test
    @SuppressWarnings("JavaUtilDate")
    public void listBuilderRefusesDuplicatesTest() {
        PublicKeysListElement.Builder builder = PublicKeysListElement.builder();
        String fp40 = "49545320414c4c2041424f555420444120484558";
        Date oneDate = new Date(12337883234L);
        Date otherDate = new Date(8888348384L);

        // Check if size of metadata is one after insert.
        builder.addMetadata(new PublicKeysListElement.PubkeyMetadataElement(new OpenPgpV4Fingerprint(fp40), oneDate));
        assertEquals(builder.build().getMetadata().size(), 1);

        // Check if size is still one after inserting element with same fp.
        builder.addMetadata(new PublicKeysListElement.PubkeyMetadataElement(new OpenPgpV4Fingerprint(fp40), otherDate));
        assertEquals(builder.build().getMetadata().size(), 1);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void malformedEntriesAreSkippedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        OpenPgpV4Fingerprint fingerprint = new OpenPgpV4Fingerprint(FINGERPRINT);
        for (String malformedEntry : MALFORMED_ENTRIES) {
            assertEquals(Collections.singleton(fingerprint),
                            parse(malformedEntry + GOOD_ENTRY, parserKind).getMetadata().keySet(), malformedEntry);
            assertEquals(Collections.singleton(fingerprint),
                            parse(GOOD_ENTRY + malformedEntry, parserKind).getMetadata().keySet(), malformedEntry);
        }

        PublicKeysListElement parsed = parse(String.join("", MALFORMED_ENTRIES), parserKind);
        assertEquals(Collections.emptyMap(), parsed.getMetadata());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void messageWithMalformedEntryIsParsedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        for (String malformedEntry : MALFORMED_ENTRIES) {
            String xml = "<message xmlns='jabber:client'>" + list(malformedEntry) + "<body>Hello World!</body></message>";
            XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
            Message message = PacketParserUtils.parseMessage(parser, XmlEnvironment.EMPTY,
                            JxmppContext.getDefaultContext());

            assertEquals("Hello World!", message.getBody(), malformedEntry);
            assertNotNull(message.getExtension(PublicKeysListElement.class), malformedEntry);
        }
    }

    @SuppressWarnings("UndefinedEquals")
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void newestDateOfDuplicateIsKeptTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException, ParseException {
        String olderEntry = "<pubkey-metadata v4-fingerprint='" + FINGERPRINT + "' date='1999-03-01T15:26:12.000+00:00'/>";
        Date newestDate = XmppDateTime.parseXEP0082Date(DATE);
        for (String entries : new String[] { olderEntry + GOOD_ENTRY, GOOD_ENTRY + olderEntry }) {
            PublicKeysListElement parsed = parse(entries, parserKind);
            assertEquals(1, parsed.getMetadata().size());
            assertEquals(newestDate, parsed.getMetadata().get(new OpenPgpV4Fingerprint(FINGERPRINT)).getDate());
        }
    }
}
