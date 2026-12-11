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
package org.jivesoftware.smack.parsing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.jivesoftware.smack.Smack;
import org.jivesoftware.smack.SmackConfiguration;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;

public class ElementDepthLimitTest {

    /**
     * The limit most tests lower the maximum element depth to. The documents of those tests are kept far below a
     * depth of 100, as the StAX parser of newer JDKs has an own limit of 100 by default.
     */
    private static final int LOWERED_MAX_ELEMENT_DEPTH = 16;

    /**
     * The maximum element depth which is used by default.
     */
    private static final int DEFAULT_MAX_ELEMENT_DEPTH = 128;

    private static final String DEEP_ELEMENT = "a";
    private static final String DEEP_NAMESPACE = "urn:example:deep";

    private static final String STREAM_OPEN = "<stream:stream xmlns='jabber:client' xmlns:stream='http://etherx.jabber.org/streams' version='1.0'>";
    private static final String STREAM_CLOSE = "</stream:stream>";

    /**
     * The depth of a stanza within a stream, the stream element has depth 1.
     */
    private static final int STANZA_DEPTH = 2;

    /**
     * Create an element which contains itself the given number of times, including the outermost element.
     *
     * @param element the name of the element.
     * @param namespace the namespace of the element.
     * @param nestedElements the number of elements.
     * @return the XML of the nested elements.
     */
    private static String nest(String element, String namespace, int nestedElements) {
        StringBuilder sb = new StringBuilder();
        sb.append('<').append(element).append(" xmlns='").append(namespace).append("'>");
        for (int i = 1; i < nestedElements; i++) {
            sb.append('<').append(element).append('>');
        }
        for (int i = 0; i < nestedElements; i++) {
            sb.append("</").append(element).append('>');
        }
        return sb.toString();
    }

    /**
     * Create a stream with two messages, where the first one has an extension element without a provider which is
     * nested as often as requested. The outermost of those elements has the depth 3, hence the innermost has the depth
     * {@code nestedElements + 2}.
     *
     * @param nestedElements the number of nested elements.
     * @return the XML of the stream.
     */
    private static String streamWithDeepMessage(int nestedElements) {
        return STREAM_OPEN
                        + "<message id='deep'>"
                        + nest(DEEP_ELEMENT, DEEP_NAMESPACE, nestedElements)
                        + "<body>x</body>"
                        + "</message>"
                        + "<message id='next'>"
                        + "<body>next</body>"
                        + "</message>"
                        + STREAM_CLOSE;
    }

    private static Stanza parseStanza(XmlPullParser parser) throws XmlPullParserException, SmackParsingException, IOException {
        return PacketParserUtils.parseStanza(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
    }

    /**
     * Count the nested elements of the extension element without a provider of the given message.
     *
     * @param message the parsed message.
     * @return the number of nested elements, including the outermost one.
     */
    private static int countNestedElements(Message message) {
        int nestedElements = 0;
        StandardExtensionElement element = (StandardExtensionElement) message.getExtensionElement(DEEP_ELEMENT, DEEP_NAMESPACE);
        while (element != null) {
            nestedElements++;
            List<StandardExtensionElement> children = element.getElements();
            assertTrue(children.size() <= 1);
            element = children.isEmpty() ? null : children.get(0);
        }
        return nestedElements;
    }

    /**
     * Assert that the stanza the parser is positioned at can be skipped, just like a connection does it after a stanza
     * failed to parse, and that the stanza which follows is the message with the body "next".
     *
     * @param parser the parser, positioned somewhere within the first stanza.
     * @throws Exception if an exception occurs.
     */
    private static void assertStanzaCanBeSkippedAndNextMessageParses(XmlPullParser parser) throws Exception {
        PacketParserUtils.parseContentDepth(parser, STANZA_DEPTH);
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals(STANZA_DEPTH, parser.getDepth());
        assertEquals(Message.ELEMENT, parser.getName());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals(STANZA_DEPTH, parser.getDepth());
        Message nextMessage = (Message) parseStanza(parser);
        assertEquals("next", nextMessage.getStanzaId());
        assertEquals("next", nextMessage.getBody());
    }

    @Test
    public void maxElementDepthSetterTest() {
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        try {
            assertThrows(IllegalArgumentException.class, () -> SmackConfiguration.setMaxElementDepth(0));
            assertThrows(IllegalArgumentException.class, () -> SmackConfiguration.setMaxElementDepth(-1));
            assertEquals(previousMaxElementDepth, SmackConfiguration.getMaxElementDepth());

            SmackConfiguration.setMaxElementDepth(1);
            assertEquals(1, SmackConfiguration.getMaxElementDepth());

            SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
            assertEquals(LOWERED_MAX_ELEMENT_DEPTH, SmackConfiguration.getMaxElementDepth());
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void elementWithoutProviderExceedingMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The innermost element has the depth 42.
        final String stream = streamWithDeepMessage(40);

        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            XmlPullParser parser = SmackTestUtil.getParserFor(stream, Message.ELEMENT, parserKind);
            assertEquals(STANZA_DEPTH, parser.getDepth());

            XmlPullParserException exception = assertThrows(XmlPullParserException.class, () -> parseStanza(parser));
            // The first element which exceeds the limit stops the descent.
            assertEquals(LOWERED_MAX_ELEMENT_DEPTH + 1, parser.getDepth());
            assertTrue(exception.getMessage().contains(Integer.toString(LOWERED_MAX_ELEMENT_DEPTH + 1)), exception.getMessage());
            assertTrue(exception.getMessage().contains(Integer.toString(LOWERED_MAX_ELEMENT_DEPTH)), exception.getMessage());

            assertStanzaCanBeSkippedAndNextMessageParses(parser);
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void elementWithoutProviderAtMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The innermost element has exactly the depth of the limit.
        final int nestedElements = LOWERED_MAX_ELEMENT_DEPTH - STANZA_DEPTH;
        final String stream = streamWithDeepMessage(nestedElements);

        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            XmlPullParser parser = SmackTestUtil.getParserFor(stream, Message.ELEMENT, parserKind);

            Message message = (Message) parseStanza(parser);
            assertEquals("deep", message.getStanzaId());
            assertEquals("x", message.getBody());

            assertEquals(nestedElements, countNestedElements(message));

            assertStanzaCanBeSkippedAndNextMessageParses(parser);
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void elementAtDefaultMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        assertEquals(DEFAULT_MAX_ELEMENT_DEPTH, SmackConfiguration.getMaxElementDepth());
        // The innermost element has exactly the depth of the default limit. This is deeper than what the StAX parser
        // of newer JDKs accepts by default.
        final int nestedElements = DEFAULT_MAX_ELEMENT_DEPTH - STANZA_DEPTH;
        final String stream = streamWithDeepMessage(nestedElements);

        XmlPullParser parser = SmackTestUtil.getParserFor(stream, Message.ELEMENT, parserKind);

        Message message = (Message) parseStanza(parser);
        assertEquals("deep", message.getStanzaId());
        assertEquals("x", message.getBody());

        assertEquals(nestedElements, countNestedElements(message));

        assertStanzaCanBeSkippedAndNextMessageParses(parser);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void messageWithThousandsOfNestedElementsTest(SmackTestUtil.XmlPullParserKind parserKind) throws Throwable {
        assertEquals(DEFAULT_MAX_ELEMENT_DEPTH, SmackConfiguration.getMaxElementDepth());
        final String stream = streamWithDeepMessage(20000);

        // Smack should not be initialized by the thread with the small stack.
        Smack.ensureInitialized();

        // Parse in a thread with a small stack, so that the outcome does not depend on the stack size of the thread
        // which runs the test: descending into all nested elements exhausts this stack for sure.
        final AtomicReference<Throwable> throwable = new AtomicReference<>();
        Thread thread = new Thread(null, () -> {
            try {
                XmlPullParser parser = SmackTestUtil.getParserFor(stream, Message.ELEMENT, parserKind);

                assertThrows(XmlPullParserException.class, () -> parseStanza(parser));
                assertEquals(DEFAULT_MAX_ELEMENT_DEPTH + 1, parser.getDepth());

                assertStanzaCanBeSkippedAndNextMessageParses(parser);
            } catch (Throwable t) {
                throwable.set(t);
            }
        }, "deep-nesting", 256 * 1024);
        thread.start();
        thread.join();

        if (throwable.get() != null) {
            throw throwable.get();
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void providerNestingItselfExceedingMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The element is parsed stand-alone, hence the outermost element has the depth 1 and the innermost one exceeds
        // the limit by one.
        final String nestedElements = nest(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE, LOWERED_MAX_ELEMENT_DEPTH + 1);

        final SelfNestingProvider provider = new SelfNestingProvider();
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        ProviderManager.addExtensionProvider(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE, provider);
        try {
            XmlPullParser parser = SmackTestUtil.getParserFor(nestedElements, parserKind);

            assertThrows(XmlPullParserException.class, () -> PacketParserUtils.parseExtensionElement(
                            SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE, parser, null, JxmppContext.getDefaultContext()));
            // The provider was not invoked for the element which exceeds the limit.
            assertEquals(LOWERED_MAX_ELEMENT_DEPTH, provider.invocations);
            assertEquals(LOWERED_MAX_ELEMENT_DEPTH + 1, parser.getDepth());
        } finally {
            ProviderManager.removeExtensionProvider(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE);
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void providerNestingItselfAtMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The element is parsed stand-alone, hence the innermost element has exactly the depth of the limit.
        final String nestedElements = nest(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE, LOWERED_MAX_ELEMENT_DEPTH);

        final SelfNestingProvider provider = new SelfNestingProvider();
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        ProviderManager.addExtensionProvider(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE, provider);
        try {
            XmlPullParser parser = SmackTestUtil.getParserFor(nestedElements, parserKind);

            XmlElement element = PacketParserUtils.parseExtensionElement(SelfNestingProvider.ELEMENT,
                            SelfNestingProvider.NAMESPACE, parser, null, JxmppContext.getDefaultContext());
            assertNotNull(element);
            assertEquals(LOWERED_MAX_ELEMENT_DEPTH, provider.invocations);
            assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
            assertEquals(1, parser.getDepth());
        } finally {
            ProviderManager.removeExtensionProvider(SelfNestingProvider.ELEMENT, SelfNestingProvider.NAMESPACE);
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    /**
     * A provider which, like the providers of elements which embed arbitrary extension elements do, parses its child
     * elements via {@link PacketParserUtils#parseExtensionElement(String, String, XmlPullParser, XmlEnvironment, JxmppContext)}.
     * As the element it is registered for contains itself in the tests, it descends recursively.
     */
    private static final class SelfNestingProvider extends ExtensionElementProvider<StandardExtensionElement> {

        private static final String ELEMENT = "nest";
        private static final String NAMESPACE = "urn:example:nesting";

        private int invocations;

        @Override
        public StandardExtensionElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
            invocations++;

            outerloop: while (true) {
                XmlPullParser.Event event = parser.next();
                switch (event) {
                case START_ELEMENT:
                    PacketParserUtils.parseExtensionElement(parser.getName(), parser.getNamespace(), parser, xmlEnvironment, jxmppContext);
                    break;
                case END_ELEMENT:
                    if (parser.getDepth() == initialDepth) {
                        break outerloop;
                    }
                    break;
                default:
                    // Catch all for incomplete switch (MissingCasesInEnumSwitch) statement.
                    break;
                }
            }

            return new StandardExtensionElement(ELEMENT, NAMESPACE);
        }
    }
}
