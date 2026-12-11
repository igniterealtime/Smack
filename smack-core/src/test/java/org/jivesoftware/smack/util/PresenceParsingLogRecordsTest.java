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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.test.util.ElementParserUtils;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests that the number of log records which are published while a presence is parsed does not depend on the number
 * of child elements the sender put into the presence.
 */
public class PresenceParsingLogRecordsTest {

    private static final int CHILD_ELEMENT_COUNT = 1000;

    private static final String FROM = "romeo@example.org/orchard";

    private static final String STATUS = "In the orchard";

    private static String presenceWith(String childElement) {
        StringBuilder sb = new StringBuilder();
        sb.append("<presence xmlns='jabber:client' from='").append(FROM).append("'>");
        sb.append("<status>").append(STATUS).append("</status>");
        for (int i = 0; i < CHILD_ELEMENT_COUNT; i++) {
            sb.append(childElement);
        }
        sb.append("<priority>5</priority>");
        sb.append("</presence>");
        return sb.toString();
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyFailingExtensionElementsTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // An extension element without a namespace fails to parse, since StandardExtensionElement requires one.
        String stanza = presenceWith("<x xmlns=''/>");
        XmlPullParser parser = SmackTestUtil.getParserFor(stanza, parserKind);

        Presence presence;
        List<LogRecord> records;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(PacketParserUtils.class, Level.INFO)) {
            presence = ElementParserUtils.parsePresence(parser);
            records = counter.getRecords();
        }

        // Assert that the extension elements did indeed fail to parse.
        assertTrue(presence.getExtensions().isEmpty());

        assertEquals(1, records.size());
        LogRecord record = records.get(0);
        assertEquals(Level.WARNING, record.getLevel());
        assertTrue(record.getMessage().contains(FROM));
        // Only the sender is logged, not what was parsed of the presence so far.
        assertFalse(record.getMessage().contains(STATUS));

        // The presence is parsed up to its end.
        assertEquals(FROM, presence.getFrom().toString());
        assertEquals(STATUS, presence.getStatus());
        assertEquals(5, presence.getPriority());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyEmptyShowElementsTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        String stanza = presenceWith("<show/>");
        XmlPullParser parser = SmackTestUtil.getParserFor(stanza, parserKind);

        Presence presence;
        int recordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(PacketParserUtils.class, Level.INFO)) {
            presence = ElementParserUtils.parsePresence(parser);
            recordCount = counter.getCount();
        }

        assertEquals(0, recordCount);

        assertEquals(Presence.Mode.available, presence.getMode());
        assertEquals(STATUS, presence.getStatus());
        assertEquals(5, presence.getPriority());
    }
}
