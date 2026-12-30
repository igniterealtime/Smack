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
package org.jivesoftware.smackx.pep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.stream.Collectors;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.mood.element.MoodElement;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.EntityBareJid;

public class PepManagerTest extends SmackTestSuite {

    private static final String NODE = "org.example.node";

    private static final String MOOD_ITEM = "<item id='mood'><mood xmlns='http://jabber.org/protocol/mood'><happy/></mood></item>";
    private static final String END_ITEM = "<item id='end'><mood xmlns='http://jabber.org/protocol/mood'><happy/></mood></item>";

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void itemWithPayload(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException, InterruptedException {
        assertEvents(parserKind, MOOD_ITEM, "event mood");
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void itemWithoutPayload(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException, InterruptedException {
        assertEvents(parserKind, "<item id='empty'/>" + MOOD_ITEM, "no-payload empty", "event mood");
        assertEvents(parserKind, MOOD_ITEM + "<item/>", "event mood", "no-payload null");
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void retractedItemIsSkipped(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException, InterruptedException {
        assertEvents(parserKind, "<retract id='retracted'/>" + MOOD_ITEM, "event mood");
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void payloadOfOtherTypeIsSkipped(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException, InterruptedException {
        // No provider is registered for this payload.
        assertEvents(parserKind, "<item id='a'><foo xmlns='urn:example:unknown'/></item>" + MOOD_ITEM, "event mood");
        // An ExtensionElement of another type.
        assertEvents(parserKind, "<item id='b'><geoloc xmlns='http://jabber.org/protocol/geoloc'/></item>" + MOOD_ITEM,
                        "event mood");
        // A known element, which is no ExtensionElement.
        assertEvents(parserKind, "<item id='c'><active xmlns='http://jabber.org/protocol/chatstates'/></item>"
                        + MOOD_ITEM, "event mood");
    }

    private static void assertEvents(SmackTestUtil.XmlPullParserKind parserKind, String items, String... expectedEvents)
                    throws XmlPullParserException, IOException, SmackParsingException, InterruptedException {
        List<String> events = new CopyOnWriteArrayList<>();
        List<String> eventsOfSecondListener = new CopyOnWriteArrayList<>();
        CountDownLatch end = new CountDownLatch(2);

        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        PepManager pepManager = PepManager.getInstanceFor(connection);
        pepManager.addPepEventListener(NODE, MoodElement.class, new RecordingListener(events, end));
        pepManager.addPepEventListener(NODE, MoodElement.class, new RecordingListener(eventsOfSecondListener, end));

        List<String> warnings;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(PepManager.class, Level.INFO)) {
            connection.processStanza(parseEvent(parserKind, items));
            // The events of one entity are processed in order, so everything was delivered once this one is.
            connection.processStanza(parseEvent(parserKind, END_ITEM));
            assertTrue(end.await(30, TimeUnit.SECONDS));
            warnings = counter.getRecords().stream().map(r -> r.getMessage()).collect(Collectors.toList());
        }

        assertEquals(List.of(expectedEvents), events);
        assertEquals(List.of(expectedEvents), eventsOfSecondListener);
        assertEquals(List.of(), warnings);
    }

    private static Message parseEvent(SmackTestUtil.XmlPullParserKind parserKind, String items)
                    throws XmlPullParserException, IOException, SmackParsingException {
        String message = "<message xmlns='jabber:client' from='juliet@example.org' type='headline'>"
                        + "<event xmlns='http://jabber.org/protocol/pubsub#event'>"
                        + "<items node='" + NODE + "'>" + items + "</items>"
                        + "</event></message>";
        return PacketParserUtils.parseMessage(SmackTestUtil.getParserFor(message, parserKind),
                        XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
    }

    private static final class RecordingListener implements PepEventListener<MoodElement> {
        private final List<String> events;
        private final CountDownLatch end;

        private RecordingListener(List<String> events, CountDownLatch end) {
            this.events = events;
            this.end = end;
        }

        @Override
        public void onPepEvent(EntityBareJid from, MoodElement event, String id, Message carrierMessage) {
            if (id.equals("end")) {
                end.countDown();
                return;
            }
            events.add("event " + id);
        }

        @Override
        public void onPepEventWithoutPayload(EntityBareJid from, String id, Message carrierMessage) {
            events.add("no-payload " + id);
        }
    }
}
