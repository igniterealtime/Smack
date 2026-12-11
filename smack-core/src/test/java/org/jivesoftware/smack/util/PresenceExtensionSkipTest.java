/*
 *
 * Copyright 2026 Florian Schmaus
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
package org.jivesoftware.smack.util;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.logging.Level;

import org.jivesoftware.smack.SmackConfiguration;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;

/**
 * Tests that the remainder of an extension element of a presence which failed to parse is skipped, and that nothing
 * else is.
 */
public class PresenceExtensionSkipTest {

    private static Presence parsePresence(String presence, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        XmlPullParser parser = SmackTestUtil.getParserFor(presence, parserKind);
        Presence parsedPresence = PacketParserUtils.parsePresence(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());

        // The parser must be positioned at the end tag of the presence.
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals(Presence.ELEMENT, parser.getName());
        assertEquals(1, parser.getDepth());

        return parsedPresence;
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void contentOfExtensionExceedingMaxElementDepthIsSkippedTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        final int maxElementDepth = 16;
        // The presence has the depth 1 and its extension element the depth 2. Hence the innermost of the nested
        // elements has the depth 32, and the elements within it, which look like the ones of a presence, the depth 33.
        final int nestedElements = 30;

        StringBuilder sb = new StringBuilder();
        sb.append("<presence from='juliet@example.org/balcony' id='deep'>");
        sb.append("<x xmlns='urn:example:deep'>");
        for (int i = 0; i < nestedElements; i++) {
            sb.append("<a>");
        }
        sb.append("<show>dnd</show>");
        sb.append("<status>inner</status>");
        sb.append("<priority>5</priority>");
        for (int i = 0; i < nestedElements; i++) {
            sb.append("</a>");
        }
        sb.append("</x>");
        sb.append("<status>ok</status>");
        sb.append("</presence>");

        final Presence presence;
        final int warnings;
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(maxElementDepth);
        try (LogRecordCounter logRecordCounter = LogRecordCounter.attachTo(PacketParserUtils.class, Level.WARNING)) {
            presence = parsePresence(sb.toString(), parserKind);
            warnings = logRecordCounter.getCount();
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }

        assertAll(
                        // The element which follows the extension element is parsed.
                        () -> assertEquals("ok", presence.getStatus()),
                        // The content of the extension element is not processed as content of the presence.
                        () -> assertEquals(Presence.Mode.available, presence.getMode()),
                        () -> assertEquals(0, presence.getPriority()),
                        () -> assertTrue(presence.getExtensions().isEmpty()),
                        () -> assertNull(presence.getExtensionElement("x", "urn:example:deep")),
                        // The failure is logged once, and not once for every element of the extension element
                        // which follows the one that exceeds the maximum element depth.
                        () -> assertEquals(1, warnings));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void elementAfterExtensionWhichFailedAtItsEndTagIsParsedTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        final String presenceString = "<presence from='juliet@example.org/balcony' id='consumed'>"
                        + "<" + ThrowingProvider.ELEMENT + " xmlns='" + ThrowingProvider.NAMESPACE + "'>"
                        + "<show>dnd</show>"
                        + "</" + ThrowingProvider.ELEMENT + ">"
                        + "<status>ok</status>"
                        + "</presence>";

        final Presence presence;
        final int warnings;
        // This provider consumes the whole element before it throws.
        ProviderManager.addExtensionProvider(ThrowingProvider.ELEMENT, ThrowingProvider.NAMESPACE, new ThrowingProvider(0));
        try (LogRecordCounter logRecordCounter = LogRecordCounter.attachTo(PacketParserUtils.class, Level.WARNING)) {
            presence = parsePresence(presenceString, parserKind);
            warnings = logRecordCounter.getCount();
        } finally {
            ProviderManager.removeExtensionProvider(ThrowingProvider.ELEMENT, ThrowingProvider.NAMESPACE);
        }

        assertEquals("ok", presence.getStatus());
        assertEquals(Presence.Mode.available, presence.getMode());
        assertTrue(presence.getExtensions().isEmpty());
        assertEquals(1, warnings);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void elementAfterExtensionWhichFailedAfterItsEndTagIsParsedTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        final String presenceString = "<presence from='juliet@example.org/balcony' id='left'>"
                        + "<" + ThrowingProvider.ELEMENT + " xmlns='" + ThrowingProvider.NAMESPACE + "'>"
                        + "<show>dnd</show>"
                        + "</" + ThrowingProvider.ELEMENT + ">"
                        + "text"
                        + "<status>ok</status>"
                        + "</presence>";

        final Presence presence;
        final int warnings;
        // This provider consumes the whole element and the text which follows it before it throws. Hence the parser
        // already left the extension element.
        ProviderManager.addExtensionProvider(ThrowingProvider.ELEMENT, ThrowingProvider.NAMESPACE, new ThrowingProvider(1));
        try (LogRecordCounter logRecordCounter = LogRecordCounter.attachTo(PacketParserUtils.class, Level.WARNING)) {
            presence = parsePresence(presenceString, parserKind);
            warnings = logRecordCounter.getCount();
        } finally {
            ProviderManager.removeExtensionProvider(ThrowingProvider.ELEMENT, ThrowingProvider.NAMESPACE);
        }

        assertEquals("ok", presence.getStatus());
        assertEquals(Presence.Mode.available, presence.getMode());
        assertTrue(presence.getExtensions().isEmpty());
        assertEquals(1, warnings);
    }

    /**
     * A provider which consumes the element it is registered for, and optionally some of the events which follow it,
     * and then fails.
     */
    private static final class ThrowingProvider extends ExtensionElementProvider<StandardExtensionElement> {

        private static final String ELEMENT = "throw";
        private static final String NAMESPACE = "urn:example:throw";

        private final int eventsToConsumeAfterEndTag;

        private ThrowingProvider(int eventsToConsumeAfterEndTag) {
            this.eventsToConsumeAfterEndTag = eventsToConsumeAfterEndTag;
        }

        @Override
        public StandardExtensionElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
            ParserUtils.forwardToEndTagOfDepth(parser, initialDepth);
            for (int i = 0; i < eventsToConsumeAfterEndTag; i++) {
                parser.next();
            }
            throw new SmackParsingException("Test exception of " + ThrowingProvider.class.getSimpleName());
        }
    }
}
