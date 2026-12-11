/*
 *
 * Copyright 2019 Aditya Borikar.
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
package org.jivesoftware.smackx.usertune;

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.SmackTestUtil.XmlPullParserKind;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.usertune.element.UserTuneElement;
import org.jivesoftware.smackx.usertune.provider.UserTuneProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;

public class UserTuneElementTest extends SmackTestSuite {

    private static final int PARSE_TIMEOUT_SECONDS = 10;

    private final String xml = "<tune xmlns='http://jabber.org/protocol/tune'>" +
            "<artist>Yes</artist>" +
            "<length>686</length>" +
            "<rating>8</rating>" +
            "<source>Yessongs</source>" +
            "<title>Heart of the Sunrise</title>" +
            "<track>3</track>" +
            "<uri>http://www.yesworld.com/lyrics/Fragile.html#9</uri>" +
            "</tune>";

    @Test
    public void toXmlTest() throws IOException, XmlPullParserException, SmackParsingException, URISyntaxException {

        URI uri = new URI("http://www.yesworld.com/lyrics/Fragile.html#9");

        UserTuneElement.Builder builder = UserTuneElement.getBuilder();
        UserTuneElement userTuneElement = builder.setArtist("Yes")
                .setLength(686)
                .setRating(8)
                .setSource("Yessongs")
                .setTitle("Heart of the Sunrise")
                .setTrack("3")
                .setUri(uri)
                .build();
        assertXmlSimilar(xml, userTuneElement.toXML().toString());
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void userTuneElementProviderTest(XmlPullParserKind parserKind) throws XmlPullParserException, IOException, SmackParsingException {
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        UserTuneElement parsed = UserTuneProvider.INSTANCE.parse(parser);
        assertXmlSimilar(xml, parsed.toXML().toString());
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void knownChildElementsTest(XmlPullParserKind parserKind) throws Exception {
        UserTuneElement tune = parseTune(xml, parserKind);

        assertEquals("Yes", tune.getArtist());
        assertEquals(686, tune.getLength().intValue());
        assertEquals(8, tune.getRating());
        assertEquals("Yessongs", tune.getSource());
        assertEquals("Heart of the Sunrise", tune.getTitle());
        assertEquals("3", tune.getTrack());
        assertEquals(new URI("http://www.yesworld.com/lyrics/Fragile.html#9"), tune.getUri());
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void emptyTuneTest(XmlPullParserKind parserKind) throws Exception {
        UserTuneElement tune = parseTune("<tune xmlns='http://jabber.org/protocol/tune'/>", parserKind);

        assertEmpty(tune);
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void whitespaceBetweenChildElementsTest(XmlPullParserKind parserKind) throws Exception {
        String tuneXml = "<tune xmlns='http://jabber.org/protocol/tune'>\n" +
                        "  <artist>Yes</artist>\n" +
                        "\t<length>686</length> \r\n" +
                        "  <title>Heart of the Sunrise</title>\n" +
                        "\n" +
                        "</tune>";
        UserTuneElement tune = parseTune(tuneXml, parserKind);

        assertEquals("Yes", tune.getArtist());
        assertEquals(686, tune.getLength().intValue());
        assertEquals("Heart of the Sunrise", tune.getTitle());
        assertNull(tune.getRating());
        assertNull(tune.getSource());
        assertNull(tune.getTrack());
        assertNull(tune.getUri());
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void childElementOfOtherNamespaceOnlyTest(XmlPullParserKind parserKind) throws Exception {
        String tuneXml = "<tune xmlns='http://jabber.org/protocol/tune'>" +
                        "<artist xmlns='test:other'>x</artist>" +
                        "</tune>";
        UserTuneElement tune = parseTune(tuneXml, parserKind);

        assertEmpty(tune);
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void childElementOfOtherNamespaceAfterKnownChildElementTest(XmlPullParserKind parserKind) throws Exception {
        String tuneXml = "<tune xmlns='http://jabber.org/protocol/tune'>" +
                        "<artist>Yes</artist>" +
                        "<artist xmlns='test:other'>No</artist>" +
                        "<title>T</title>" +
                        "</tune>";
        UserTuneElement tune = parseTune(tuneXml, parserKind);

        assertEquals("Yes", tune.getArtist());
        assertEquals("T", tune.getTitle());
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void unknownChildElementOnlyTest(XmlPullParserKind parserKind) throws Exception {
        String tuneXml = "<tune xmlns='http://jabber.org/protocol/tune'>" +
                        "<foo/>" +
                        "</tune>";
        UserTuneElement tune = parseTune(tuneXml, parserKind);

        assertEmpty(tune);
    }

    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void unknownChildElementWithContentTest(XmlPullParserKind parserKind) throws Exception {
        String tuneXml = "<tune xmlns='http://jabber.org/protocol/tune'>" +
                        "<artist>Yes</artist>" +
                        "<foo><bar>t</bar><artist>No</artist>tail</foo>" +
                        "<title>T</title>" +
                        "</tune>";
        UserTuneElement tune = parseTune(tuneXml, parserKind);

        // The artist element within the unknown element is not a child element of the tune element.
        assertEquals("Yes", tune.getArtist());
        assertEquals("T", tune.getTitle());
        assertNull(tune.getLength());
        assertNull(tune.getRating());
        assertNull(tune.getSource());
        assertNull(tune.getTrack());
        assertNull(tune.getUri());
    }

    /**
     * Test that the provider stops at the end tag of the tune element, also if it skipped child elements: the element
     * which follows the tune element is only parsed correctly if the provider did neither stop too early nor consume
     * too much.
     *
     * @param parserKind the parser kind to test.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(value = SmackTestUtil.XmlPullParserKind.class)
    public void tuneWithSkippedChildElementsInMessageTest(XmlPullParserKind parserKind) throws Exception {
        String messageXml = "<message xmlns='jabber:client' from='romeo@montague.example/orchard' to='juliet@capulet.example'>" +
                        "<tune xmlns='http://jabber.org/protocol/tune'>" +
                        "<artist>Yes</artist>" +
                        "<foo><bar>t</bar><artist>No</artist>tail</foo>" +
                        "<title xmlns='test:other'>No</title>" +
                        "<title>T</title>" +
                        "<baz/>" +
                        "</tune>" +
                        "<body>after</body>" +
                        "</message>";
        Stanza stanza = callWithTimeout(() -> {
            XmlPullParser parser = SmackTestUtil.getParserFor(messageXml, parserKind);
            return PacketParserUtils.parseStanza(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
        });

        Message message = (Message) stanza;
        assertEquals("after", message.getBody());
        assertTrue(UserTuneElement.hasUserTuneElement(message));
        UserTuneElement tune = UserTuneElement.from(message);
        assertEquals("Yes", tune.getArtist());
        assertEquals("T", tune.getTitle());
    }

    private static void assertEmpty(UserTuneElement tune) {
        assertNotNull(tune);
        assertNull(tune.getArtist());
        assertNull(tune.getLength());
        assertNull(tune.getRating());
        assertNull(tune.getSource());
        assertNull(tune.getTitle());
        assertNull(tune.getTrack());
        assertNull(tune.getUri());
    }

    private static UserTuneElement parseTune(String tuneXml, XmlPullParserKind parserKind)
                    throws InterruptedException, ExecutionException {
        return callWithTimeout(() -> SmackTestUtil.parse(tuneXml, UserTuneProvider.class, parserKind));
    }

    /**
     * Invoke the given callable in a daemon thread and fail if it does not finish in time. A parser which loops
     * endlessly does not react to an interrupt. Hence it must not run in the thread of the test, where it would hang
     * the build instead of failing the test, nor in a non-daemon thread, which would keep the JVM alive.
     *
     * @param callable the callable to invoke.
     * @param <V> the type of the result.
     * @return the result of the callable.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the callable threw.
     */
    private static <V> V callWithTimeout(Callable<V> callable) throws InterruptedException, ExecutionException {
        FutureTask<V> futureTask = new FutureTask<>(callable);
        Thread thread = new Thread(futureTask, UserTuneElementTest.class.getSimpleName() + " parser");
        thread.setDaemon(true);
        thread.start();
        try {
            return futureTask.get(PARSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("Parsing did not finish within " + PARSE_TIMEOUT_SECONDS + " seconds", e);
        }
    }
}
