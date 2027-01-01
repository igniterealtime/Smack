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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;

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

public class PublicKeysListElementTest extends SmackTestSuite {

    private static final OpenPgpV4Fingerprint FINGERPRINT = OpenPgpV4Fingerprint.from("1357B01865B2503C18453D208CAC2A9678548E35");
    private static final OpenPgpV4Fingerprint OTHER_FINGERPRINT = OpenPgpV4Fingerprint.from("67819B343B2AB70DED9320872C6464AF2A8E4C02");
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
            "<foo xmlns=''/>",
            "<foo><bar><foo xmlns=''><bar/></foo></bar></foo>",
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
                        OpenPgpV4Fingerprint.from("1357B01865B2503C18453D208CAC2A9678548E35"), date1);
        PublicKeysListElement.PubkeyMetadataElement child2 =
                new PublicKeysListElement.PubkeyMetadataElement(
                        OpenPgpV4Fingerprint.from("67819B343B2AB70DED9320872C6464AF2A8E4C02"), date2);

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
        builder.addMetadata(new PublicKeysListElement.PubkeyMetadataElement(OpenPgpV4Fingerprint.from(fp40), oneDate));
        assertEquals(builder.build().getMetadata().size(), 1);

        // Check if size is still one after inserting element with same fp.
        builder.addMetadata(new PublicKeysListElement.PubkeyMetadataElement(OpenPgpV4Fingerprint.from(fp40), otherDate));
        assertEquals(builder.build().getMetadata().size(), 1);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void malformedEntriesAreSkippedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        for (String malformedEntry : MALFORMED_ENTRIES) {
            assertEquals(Collections.singleton(FINGERPRINT),
                            parse(malformedEntry + GOOD_ENTRY, parserKind).getMetadata().keySet(), malformedEntry);
            assertEquals(Collections.singleton(FINGERPRINT),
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

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void entryWithElementWithoutNamespaceIsUsedTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String entry = GOOD_ENTRY.replace("/>", "><foo xmlns=''><bar/></foo></pubkey-metadata>");
        PublicKeysListElement parsed = parse(entry + GOOD_ENTRY.replace(FINGERPRINT, OTHER_FINGERPRINT), parserKind);
        assertEquals(new HashSet<>(Arrays.asList(FINGERPRINT, OTHER_FINGERPRINT)), parsed.getMetadata().keySet());
        assertEquals(Collections.emptyList(), parsed.getUnknownEntries());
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
            assertEquals(newestDate, parsed.getMetadata().get(FINGERPRINT).getDate());
        }
    }

    /**
     * The entries belong to other clients of the account, which would not notice that they are gone.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the XML is invalid.
     * @throws IOException never.
     * @throws SmackParsingException if an element is invalid.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void entriesAreKeptAsTheyAreTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String[] entries = {
            // Known, but with a date that Smack writes differently, and with something from the future.
            "<pubkey-metadata v4-fingerprint='" + FINGERPRINT + "' date='2018-03-01T15:26:12Z' foo='bar'><foo>&lt;</foo></pubkey-metadata>",
            "<pubkey-metadata v4-fingerprint='" + FINGERPRINT.toString().toLowerCase(Locale.US) + "' date='2018-03-01T15:26:12.123456Z'/>",
            // Unknown.
            "<pubkey-metadata v6-fingerprint='" + FINGERPRINT + "1357B01865B2503C18453D20' date='2018-03-01T15:26:12Z'/>",
            "<pubkey-metadata v4-fingerprint='" + FINGERPRINT + "' date='yesterday'/>",
            "<foo xmlns='urn:example:foo' xml:lang='en'><bar xmlns='urn:example:bar'>text</bar></foo>",
        };
        for (String entry : entries) {
            PublicKeysListElement parsed = parse(entry, parserKind);
            assertXmlSimilar(list(entry), parsed.toXML().toString());
            assertXmlSimilar(list(entry), parsed.asBuilder().build().toXML().toString());
            assertEquals(1, parsed.getMetadata().size() + parsed.getUnknownEntries().size());
        }

        PublicKeysListElement parsed = parse(String.join("", entries), parserKind);
        assertEquals(Collections.singleton(FINGERPRINT), parsed.getMetadata().keySet());
        assertEquals(3, parsed.getUnknownEntries().size());
        assertThrows(UnsupportedOperationException.class, () -> parsed.getUnknownEntries().clear());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void removeMetadataTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String otherEntries = "<pubkey-metadata v4-fingerprint='" + OTHER_FINGERPRINT + "' date='" + DATE + "'/>"
                        + "<pubkey-metadata xmlns='urn:example:foo' v4-fingerprint='" + FINGERPRINT + "' date='" + DATE + "'/>";
        String malformedEntry = "<pubkey-metadata v4-fingerprint=' " + FINGERPRINT.toString().toLowerCase(Locale.US) + "' date='yesterday'/>";
        for (String entry : new String[] { GOOD_ENTRY, malformedEntry, GOOD_ENTRY + malformedEntry }) {
            PublicKeysListElement parsed = parse(entry + otherEntries, parserKind);
            PublicKeysListElement.Builder builder = parsed.asBuilder();
            assertTrue(builder.removeMetadata(FINGERPRINT), entry);
            assertFalse(builder.removeMetadata(FINGERPRINT), entry);
            assertXmlSimilar(list(otherEntries), builder.build().toXML().toString());
            // The original list did not change.
            assertTrue(parsed.asBuilder().removeMetadata(FINGERPRINT));
        }
    }
}
