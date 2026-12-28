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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.api.Test;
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
     * If the remainder of a stanza which failed to parse can not be skipped, because the parser throws once more, then
     * the connection must not continue to process the stream: a parser may still deliver events after it threw, and
     * the parser is then somewhere within the stanza. In this test, the message element within the presence would
     * otherwise be processed as if it was a stanza of the stream.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void streamIsNotProcessedAfterStanzaCouldNotBeSkipped(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        XmlPullParserException skipException = new XmlPullParserException("Deliberately thrown by test");

        IllegalStateException illegalStateException = assertThrows(IllegalStateException.class,
                        () -> parseStreamWhereStanzaCanNotBeSkipped(parserKind, skipException));
        assertSame(skipException, illegalStateException.getCause());
    }

    /**
     * Like {@link #streamIsNotProcessedAfterStanzaCouldNotBeSkipped(SmackTestUtil.XmlPullParserKind)}, but the parser
     * throws a runtime exception while the remainder of the stanza is skipped.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void streamIsNotProcessedAfterSkippingStanzaThrewRuntimeException(
                    SmackTestUtil.XmlPullParserKind parserKind) throws XmlPullParserException, IOException {
        IllegalArgumentException skipException = new IllegalArgumentException("Deliberately thrown by test");

        IllegalStateException illegalStateException = assertThrows(IllegalStateException.class,
                        () -> parseStreamWhereStanzaCanNotBeSkipped(parserKind, skipException));
        assertSame(skipException, illegalStateException.getCause());
    }

    /**
     * Like {@link #streamIsNotProcessedAfterStanzaCouldNotBeSkipped(SmackTestUtil.XmlPullParserKind)}, but the parser
     * throws an I/O exception while the remainder of the stanza is skipped, which is typically the case if the
     * connection got lost. This exception has to stay distinguishable.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void streamIsNotProcessedAfterSkippingStanzaThrewIoException(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        IOException skipException = new IOException("Deliberately thrown by test");

        UncheckedIOException uncheckedIoException = assertThrows(UncheckedIOException.class,
                        () -> parseStreamWhereStanzaCanNotBeSkipped(parserKind, skipException));
        assertSame(skipException, uncheckedIoException.getCause());
    }

    /**
     * Process a stream with a presence which fails to parse, using a parser which throws the given exception once when
     * it is asked for the next event after nextText() failed, which is while the connection skips the remainder of the
     * presence, and which delivers the following events as usual. Asserts that the presence was reported as
     * unparsable stanza, and that no stanza was received, before the exception thrown by the connection is rethrown.
     *
     * @param parserKind the kind of the parser.
     * @param skipException the exception to throw while the remainder of the presence is skipped.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static void parseStreamWhereStanzaCanNotBeSkipped(SmackTestUtil.XmlPullParserKind parserKind,
                    Exception skipException) throws XmlPullParserException, IOException, InterruptedException {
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

        XmlPullParser delegate = SmackTestUtil.getParserFor(stream, parserKind);
        AtomicBoolean throwOnNext = new AtomicBoolean();
        XmlPullParser parser = (XmlPullParser) Proxy.newProxyInstance(XmlPullParser.class.getClassLoader(),
                        new Class<?>[] { XmlPullParser.class }, (proxy, method, args) -> {
                            if (method.getName().equals("next") && throwOnNext.compareAndSet(true, false)) {
                                throw skipException;
                            }
                            try {
                                return method.invoke(delegate, args);
                            } catch (InvocationTargetException e) {
                                if (method.getName().equals("nextText")) {
                                    throwOnNext.set(true);
                                }
                                throw e.getCause();
                            }
                        });

        try {
            parseStream(connection, parser);
        } finally {
            List<String> receivedStanzaIds = new ArrayList<>();
            Stanza stanza;
            while ((stanza = collector.pollResult()) != null) {
                receivedStanzaIds.add(stanza.getStanzaId());
            }
            collector.cancel();

            assertEquals(1, unparseableStanzas.size());
            assertEquals(Collections.emptyList(), receivedStanzaIds);

            String startTag;
            if (parserKind == SmackTestUtil.XmlPullParserKind.XPP3) {
                startTag = "<presence from='room@muc.example.org/nick'>";
            } else {
                startTag = "<presence xmlns='jabber:client' from='room@muc.example.org/nick'>";
            }
            assertEquals(startTag + "[Could not parse: " + skipException.getMessage() + "]",
                            unparseableStanzas.get(0).getContent().toString());
        }
    }

    /**
     * The parser has already moved past the start tag of the presence when parsing fails. The content has to include it
     * nevertheless, as otherwise the sender of the stanza is unknown.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void contentOfUnparsableStanzaIncludesStartTag(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String attributes = " from='room@muc.example.org/nick' id='&lt;1&amp;&apos;2' type='unavailable'";
        String stanza = "<presence" + attributes + "><show>away</show><status><a/></status></presence>";

        // The parser is positioned on the start tag of the 'a' element when parsing fails.
        String expected;
        if (parserKind == SmackTestUtil.XmlPullParserKind.XPP3) {
            expected = "<presence" + attributes + "><a/></status></presence>";
        } else {
            expected = "<presence xmlns='jabber:client'" + attributes
                            + "><a xmlns='jabber:client'/></status></presence>";
        }
        assertEquals(expected, getContentOfUnparsableStanza(stanza, parserKind));
    }

    /**
     * The 'from' attribute is not a valid JID, hence parsing fails while the parser is still on the start tag of the
     * stanza. The start tag must not appear twice in the content.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void startTagIsNotDuplicatedIfParserIsStillOnIt(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String remainder = " from='@example.org' id='1'><body>text</body></message>";
        String stanza = "<message" + remainder;

        String expected;
        if (parserKind == SmackTestUtil.XmlPullParserKind.XPP3) {
            expected = stanza;
        } else {
            expected = "<message xmlns='jabber:client'" + remainder;
        }
        assertEquals(expected, getContentOfUnparsableStanza(stanza, parserKind));
    }

    /**
     * An IQ request without a child element fails to parse once the parser is on the end tag of the IQ. For an
     * empty-element tag, XPP3 returns the very same tag as text of the start tag and of the end tag.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void startTagIsNotDuplicatedIfStanzaIsEmptyElementTag(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String attributes = " from='user@example.org/resource' id='1' type='get'";
        String stanza = "<iq" + attributes + "/>";

        String expected;
        if (parserKind == SmackTestUtil.XmlPullParserKind.XPP3) {
            expected = stanza;
        } else {
            expected = "<iq xmlns='jabber:client'" + attributes + "></iq>";
        }
        assertEquals(expected, getContentOfUnparsableStanza(stanza, parserKind));
    }

    /**
     * The XML is malformed right after the start tag of the stanza, before its first child element. XPP3 still claims to
     * be positioned on the start tag in this case, but the remaining content does not include it. StAX is not able to
     * continue after such an error.
     *
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @Test
    public void contentIncludesStartTagIfXmlIsMalformedRightAfterIt()
                    throws XmlPullParserException, IOException, InterruptedException {
        String startTag = "<message from='user@example.org/resource' id='1'>";
        String stanza = startTag + "text &unknown; more<body>text</body></message>";

        assertEquals(startTag + "unknown more<body>text</body></message>",
                        getContentOfUnparsableStanza(stanza, SmackTestUtil.XmlPullParserKind.XPP3));
    }

    private static String getContentOfUnparsableStanza(String stanza, SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String stream = "<stream:stream xmlns='jabber:client' xmlns:stream='http://etherx.jabber.org/streams'"
                        + " from='example.org' id='stream-id' version='1.0'>"
                        + stanza
                        + "</stream:stream>";

        DummyConnection connection = new DummyConnection();
        List<UnparseableStanza> unparseableStanzas = Collections.synchronizedList(new ArrayList<>());
        connection.setParsingExceptionCallback(unparseableStanzas::add);

        parseStream(connection, SmackTestUtil.getParserFor(stream, parserKind));

        assertEquals(1, unparseableStanzas.size());
        return unparseableStanzas.get(0).getContent().toString();
    }

    /**
     * The start tag is only required if the stanza fails to parse. Hence, not being able to get it must not affect
     * stanzas which can be parsed.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void stanzaIsProcessedIfStartTagIsUnavailable(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, InterruptedException {
        String stream = "<stream:stream xmlns='jabber:client' xmlns:stream='http://etherx.jabber.org/streams'"
                        + " from='example.org' id='stream-id' version='1.0'>"
                        + "<message from='user@example.org' id='1'><body>text</body></message>"
                        + "</stream:stream>";

        DummyConnection connection = new DummyConnection();
        StanzaCollector collector = connection.createStanzaCollector(stanza -> true);

        XmlPullParser delegate = SmackTestUtil.getParserFor(stream, parserKind);
        XmlPullParser parser = (XmlPullParser) Proxy.newProxyInstance(XmlPullParser.class.getClassLoader(),
                        new Class<?>[] { XmlPullParser.class }, (proxy, method, args) -> {
                            if (method.getName().equals("supportsRoundtrip")) {
                                throw new IllegalStateException("Deliberately thrown by test");
                            }
                            try {
                                return method.invoke(delegate, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
        parseStream(connection, parser);

        Stanza stanza = collector.pollResult();
        collector.cancel();
        assertNotNull(stanza);
        assertEquals("1", stanza.getStanzaId());
    }

    /**
     * Process the elements of the stream like the connections do: every start tag of a stanza the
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
