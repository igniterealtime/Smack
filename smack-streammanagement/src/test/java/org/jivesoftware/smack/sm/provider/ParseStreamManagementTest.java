/*
 *
 * Copyright 2014 Vyacheslav Blinov, 2017-2019 Florian Schmaus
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
package org.jivesoftware.smack.sm.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.StanzaErrorTextElement;
import org.jivesoftware.smack.parsing.SmackParsingException.RequiredAttributeMissingException;
import org.jivesoftware.smack.sm.packet.StreamManagement;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import com.jamesmurty.utils.XMLBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ParseStreamManagementTest {
    private static final Properties outputProperties = initOutputProperties();

    @Test
    public void testParseEnabled() throws Exception {
        String stanzaID = "zid615d9";
        boolean resume = true;
        String location = "test";
        int max = 42;

        String enabledStanza = XMLBuilder.create("enabled")
                .a("xmlns", "urn:xmpp:sm:3")
                .a("id", "zid615d9")
                .a("resume", String.valueOf(resume))
                .a("location", location)
                .a("max", String.valueOf(max))
                .asString(outputProperties);

        StreamManagement.Enabled enabledPacket = ParseStreamManagement.enabled(
                PacketParserUtils.getParserFor(enabledStanza));

        assertNotNull(enabledPacket);
        assertEquals(enabledPacket.getId(), stanzaID);
        assertEquals(location, enabledPacket.getLocation());
        assertEquals(resume, enabledPacket.isResumeSet());
        assertEquals(max, enabledPacket.getMaxResumptionTime());
    }


    @Test
    public void testParseEnabledInvariant() throws XmlPullParserException, IOException {
        String enabledString = new StreamManagement.Enabled("stream-id", false).toXML().toString();
        XmlPullParser parser = PacketParserUtils.getParserFor(enabledString);
        StreamManagement.Enabled enabled = ParseStreamManagement.enabled(parser);

        assertEquals(enabledString, enabled.toXML().toString());
    }

    @Test
    public void testParseFailed() throws Exception {
        String failedStanza = XMLBuilder.create("failed")
                .a("xmlns", "urn:xmpp:sm:3")
                .asString(outputProperties);

        StreamManagement.Failed failedPacket = ParseStreamManagement.failed(
                PacketParserUtils.getParserFor(failedStanza));

        assertNotNull(failedPacket);
        assertTrue(failedPacket.getStanzaErrorCondition() == null);
    }

    @Test
    public void testParseFailedError() throws Exception {
        StanzaError.Condition errorCondition = StanzaError.Condition.unexpected_request;

        String failedStanza = XMLBuilder.create("failed")
                .a("xmlns", "urn:xmpp:sm:3")
                .element(errorCondition.toString(), StanzaError.ERROR_CONDITION_AND_TEXT_NAMESPACE)
                .asString(outputProperties);

        StreamManagement.Failed failedPacket = ParseStreamManagement.failed(
                PacketParserUtils.getParserFor(failedStanza));

        assertNotNull(failedPacket);
        assertTrue(failedPacket.getStanzaErrorCondition() == errorCondition);
    }

    @Test
    public void testParseFailedWithTExt() throws XmlPullParserException, IOException {
        // @formatter:off
        final String failedNonza = "<failed h='20' xmlns='urn:xmpp:sm:3'>"
                                   +  "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                                   +  "<text xml:lang='en' xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'>"
                                   +    "Previous session timed out"
                                   +  "</text>"
                                   + "</failed>";
        // @formatter:on
        XmlPullParser parser = PacketParserUtils.getParserFor(failedNonza);

        StreamManagement.Failed failed = ParseStreamManagement.failed(parser);

        assertEquals(StanzaError.Condition.item_not_found, failed.getStanzaErrorCondition());

        List<StanzaErrorTextElement> textElements = failed.getTextElements();
        assertEquals(1, textElements.size());

        StanzaErrorTextElement textElement = textElements.get(0);
        assertEquals("Previous session timed out", textElement.getText());
        assertEquals("en", textElement.getLanguage());
    }

    @Test
    public void testParseResumed() throws Exception {
        long handledPackets = 42;
        String previousID = "zid615d9";

        String resumedStanza = XMLBuilder.create("resumed")
                .a("xmlns", "urn:xmpp:sm:3")
                .a("h", String.valueOf(handledPackets))
                .a("previd", previousID)
                .asString(outputProperties);

        StreamManagement.Resumed resumedPacket = ParseStreamManagement.resumed(
                PacketParserUtils.getParserFor(resumedStanza));

        assertNotNull(resumedPacket);
        assertEquals(handledPackets, resumedPacket.getHandledCount());
        assertEquals(previousID, resumedPacket.getPrevId());
    }

    @Test
    public void testParseAckAnswer() throws Exception {
        long handledPackets = 42 + 42;

        String ackStanza = XMLBuilder.create("a")
                .a("xmlns", "urn:xmpp:sm:3")
                .a("h", String.valueOf(handledPackets))
                .asString(outputProperties);

        StreamManagement.AckAnswer acknowledgementPacket = ParseStreamManagement.ackAnswer(
                PacketParserUtils.getParserFor(ackStanza));

        assertNotNull(acknowledgementPacket);
        assertEquals(handledPackets, acknowledgementPacket.getHandledCount());
    }

    /**
     * The stream management elements are not supposed to have content. But if one has, then its content is skipped:
     * the parser is forwarded to the end tag of the element, and not just to the next event.
     *
     * @param parserKind the kind of the parser.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseEnabledWithContent(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<enabled id='some-id' resume='true'><x><enabled/></x>text</enabled>",
                        "enabled", parserKind);
        final int depth = parser.getDepth();

        StreamManagement.Enabled enabled = ParseStreamManagement.enabled(parser);

        assertEquals("some-id", enabled.getId());
        assertTrue(enabled.isResumeSet());
        assertAtEndTagFollowedBySibling(parser, "enabled", depth);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseResumedWithContent(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<resumed h='5' previd='some-id'><x><resumed/></x>text</resumed>",
                        "resumed", parserKind);
        final int depth = parser.getDepth();

        StreamManagement.Resumed resumed = ParseStreamManagement.resumed(parser);

        assertEquals(5, resumed.getHandledCount());
        assertEquals("some-id", resumed.getPrevId());
        assertAtEndTagFollowedBySibling(parser, "resumed", depth);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseAckAnswerWithContent(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<a h='7'><x><a/></x>text</a>", "a", parserKind);
        final int depth = parser.getDepth();

        StreamManagement.AckAnswer ackAnswer = ParseStreamManagement.ackAnswer(parser);

        assertEquals(7, ackAnswer.getHandledCount());
        assertAtEndTagFollowedBySibling(parser, "a", depth);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseAckRequestWithContent(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<r><x><r/></x>text</r>", "r", parserKind);
        final int depth = parser.getDepth();

        ParseStreamManagement.ackRequest(parser);

        assertAtEndTagFollowedBySibling(parser, "r", depth);
    }

    /**
     * The failed element ends at its own end tag, and not at the first end tag of an element named 'failed'.
     *
     * @param parserKind the kind of the parser.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseFailedWithNestedFailedElement(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<failed h='3'>"
                        + "<x xmlns='urn:example:other'><failed/></x>"
                        + "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                        + "text"
                        + "</failed>", "failed", parserKind);
        final int depth = parser.getDepth();

        StreamManagement.Failed failed = ParseStreamManagement.failed(parser);

        assertEquals(StanzaError.Condition.item_not_found, failed.getStanzaErrorCondition());
        assertEquals(Long.valueOf(3), failed.getHandledCount());
        assertAtEndTagFollowedBySibling(parser, "failed", depth);
    }

    /**
     * The condition and the texts of a failed element are its child elements. A condition and a text which are nested
     * deeper, here within a child element of another namespace and after an element named 'failed', are not the ones
     * of the failed element.
     *
     * @param parserKind the kind of the parser.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseFailedWithConditionAndTextInNestedElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws Exception {
        XmlPullParser parser = getParserFor("<failed h='3'>"
                        + "<unexpected-request xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                        + "<text xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'>direct</text>"
                        + "<x xmlns='urn:example:other'>"
                        + "<failed/>"
                        + "<item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                        + "<text xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'>nested</text>"
                        + "</x>"
                        + "</failed>", "failed", parserKind);
        final int depth = parser.getDepth();

        StreamManagement.Failed failed = ParseStreamManagement.failed(parser);

        assertEquals(StanzaError.Condition.unexpected_request, failed.getStanzaErrorCondition());
        List<StanzaErrorTextElement> textElements = failed.getTextElements();
        assertEquals(1, textElements.size());
        assertEquals("direct", textElements.get(0).getText());
        assertEquals(Long.valueOf(3), failed.getHandledCount());
        assertAtEndTagFollowedBySibling(parser, "failed", depth);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseResumedWithoutHandledCount(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<resumed previd='some-id'/>", "resumed", parserKind);

        assertThrows(RequiredAttributeMissingException.class, () -> ParseStreamManagement.resumed(parser));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testParseAckAnswerWithoutHandledCount(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = getParserFor("<a/>", "a", parserKind);

        assertThrows(RequiredAttributeMissingException.class, () -> ParseStreamManagement.ackAnswer(parser));
    }

    /**
     * Get a parser which is positioned at the start tag of the given stream management element, which is followed by
     * a sibling element.
     *
     * @param element the stream management element.
     * @param elementName the name of the stream management element.
     * @param parserKind the kind of the parser.
     * @return the parser.
     * @throws XmlPullParserException if an error in the XML parser occurred.
     * @throws IOException if an I/O error occurred.
     */
    private static XmlPullParser getParserFor(String element, String elementName,
                    SmackTestUtil.XmlPullParserKind parserKind) throws XmlPullParserException, IOException {
        String xml = "<root xmlns='urn:xmpp:sm:3'>" + element + "<sibling/></root>";
        return SmackTestUtil.getParserFor(xml, elementName, parserKind);
    }

    private static void assertAtEndTagFollowedBySibling(XmlPullParser parser, String elementName, int depth)
                    throws XmlPullParserException, IOException {
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals(elementName, parser.getName());
        assertEquals(depth, parser.getDepth());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(depth, parser.getDepth());
    }

    private static Properties initOutputProperties() {
        Properties properties = new Properties();
        properties.put(javax.xml.transform.OutputKeys.OMIT_XML_DECLARATION, "yes");
        return properties;
    }
}
