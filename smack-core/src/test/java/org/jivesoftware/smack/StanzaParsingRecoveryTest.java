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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests that the connection continues with the next stanza of the stream after a stanza failed to parse.
 */
public class StanzaParsingRecoveryTest {

    /**
     * The status element of the presence is not a text-only element, hence the presence fails to parse. The remainder
     * of the presence has to be skipped as a whole, including the message element it contains. This message element
     * must not be processed as if it was a stanza of the stream, since its content, including its 'from' attribute,
     * is controlled by the sender of the presence and was not verified by the server.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void stanzaWithinUnparsableStanzaIsNotProcessed(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String stream = "<stream:stream xmlns='jabber:client' xmlns:stream='http://etherx.jabber.org/streams'"
                        + " from='example.org' id='stream-id' version='1.0'>"
                        + "<presence from='room@muc.example.org/nick'>"
                        + "<status><a/></status>"
                        + "<message from='victim@example.org' id='inner'><body>inner</body></message>"
                        + "</presence>"
                        + "<message from='room@muc.example.org/nick' id='outer'><body>outer</body></message>"
                        + "</stream:stream>";

        DummyConnection connection = new DummyConnection();
        List<UnparseableStanza> unparseableStanzas = Collections.synchronizedList(new ArrayList<>());
        connection.setParsingExceptionCallback(unparseableStanzas::add);
        // Stanza collectors are, unlike stanza listeners, invoked by the thread which processes the stanza.
        StanzaCollector collector = connection.createStanzaCollector(stanza -> true);

        XmlPullParser parser = SmackTestUtil.getParserFor(stream, parserKind);
        parseStream(connection, parser);

        List<String> receivedStanzaIds = new ArrayList<>();
        Stanza stanza;
        while ((stanza = collector.pollResult()) != null) {
            receivedStanzaIds.add(stanza.getStanzaId());
        }
        collector.cancel();

        assertEquals(1, unparseableStanzas.size());
        assertInstanceOf(XmlPullParserException.class, unparseableStanzas.get(0).getParsingException());
        assertEquals(Collections.singletonList("outer"), receivedStanzaIds);
    }

    /**
     * Process the elements of the stream like the reader of XMPPTCPConnection does: every start tag of a stanza the
     * parser comes across, at whatever depth, is handed to the connection, until the stream is closed.
     *
     * @param connection the connection which processes the stanzas.
     * @param parser the parser, positioned on the stream open element.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static void parseStream(DummyConnection connection, XmlPullParser parser)
                    throws XmlPullParserException, IOException, InterruptedException {
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.getEventType());
        connection.onStreamOpen(parser);

        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                switch (parser.getName()) {
                case Message.ELEMENT:
                case IQ.IQ_ELEMENT:
                case Presence.ELEMENT:
                    connection.parseAndProcessStanza(parser);
                    break;
                default:
                    break;
                }
            } else if (event == XmlPullParser.Event.END_ELEMENT) {
                if ("stream".equals(parser.getName())) {
                    return;
                }
            } else if (event == XmlPullParser.Event.END_DOCUMENT) {
                throw new AssertionError("Reached the end of the document before the stream was closed");
            }
        }
    }
}
