/*
 *
 * Copyright (C) 2007 Jive Software.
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
package org.jivesoftware.smack.packet;

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.xml.sax.SAXException;

public class MessageTest {

    @Test
    public void setMessageTypeTest() throws IOException, SAXException {
        Message.Type type = Message.Type.chat;
        Message.Type type2 = Message.Type.headline;

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message")
                .append(" type=\"")
                .append(type)
                .append("\">")
                .append("</message>");
        String control = controlBuilder.toString();

        Message messageBuildWithBuilder = StanzaBuilder.buildMessage()
                        .ofType(Message.Type.chat)
                        .build();

        assertEquals(type, messageBuildWithBuilder.getType());
        assertXmlSimilar(control, messageBuildWithBuilder.toXML(StreamOpen.CLIENT_NAMESPACE).toString());

        controlBuilder = new StringBuilder();
        controlBuilder.append("<message")
                .append(" type=\"")
                .append(type2)
                .append("\">")
                .append("</message>");
        control = controlBuilder.toString();

        Message messageTypeSet = StanzaBuilder.buildMessage()
                        .ofType(type2)
                        .build();
        assertEquals(type2, messageTypeSet.getType());
        assertXmlSimilar(control, messageTypeSet.toXML(StreamOpen.CLIENT_NAMESPACE).toString());
    }

    @Test(expected = NullPointerException.class)
    public void setNullMessageBodyTest() {
        StanzaBuilder.buildMessage()
                        .addBody(null, null)
                        .build();
    }

    @Test
    public void setMessageSubjectTest() throws IOException, SAXException {
        final String messageSubject = "This is a test of the emergency broadcast system.";

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message>")
                .append("<subject>")
                .append(messageSubject)
                .append("</subject>")
                .append("</message>");
        String control = controlBuilder.toString();

        Message message = StanzaBuilder.buildMessage()
                        .setSubject(messageSubject)
                        .build();
        assertEquals(messageSubject, message.getSubject());
        assertXmlSimilar(control, message.toXML(StreamOpen.CLIENT_NAMESPACE).toString());

        var newMessage = StanzaBuilder.buildMessageFrom(message, (String) null)
                .clearSubjects()
                .build();
        assertNull(newMessage.getSubject());
    }

    @Test
    public void oneMessageBodyTest() throws IOException, SAXException {
        final String messageBody = "This is a test of the emergency broadcast system.";

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message>")
                .append("<body>")
                .append(messageBody)
                .append("</body>")
                .append("</message>");
        String control = controlBuilder.toString();

        Message message = StanzaBuilder.buildMessage()
                        .setBody(messageBody)
                        .build();
        assertEquals(messageBody, message.getBody());
        assertXmlSimilar(control, message.toXML(StreamOpen.CLIENT_NAMESPACE).toString());
        assertTrue(message.getBodyLanguages().isEmpty());
    }

    @Test
    public void multipleMessageBodiesTest() throws IOException, SAXException {
        final String messageBody1 = "This is a test of the emergency broadcast system, 1.";
        final String lang2 = "ru";
        final String messageBody2 = "This is a test of the emergency broadcast system, 2.";
        final String lang3 = "sp";
        final String messageBody3 = "This is a test of the emergency broadcast system, 3.";

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message>")
                .append("<body>")
                .append(messageBody1)
                .append("</body>")
                .append("<body xml:lang=\"")
                .append(lang2)
                .append("\">")
                .append(messageBody2)
                .append("</body>")
                .append("<body xml:lang=\"")
                .append(lang3)
                .append("\">")
                .append(messageBody3)
                .append("</body>")
                .append("</message>");
        String control = controlBuilder.toString();

        Message message = StanzaBuilder.buildMessage()
                        .addBody(null, messageBody1)
                        .addBody(lang2, messageBody2)
                        .addBody(lang3, messageBody3)
                        .build();
        assertEquals(messageBody1, message.getBody());
        assertXmlSimilar(control, message.toXML(StreamOpen.CLIENT_NAMESPACE));

        Collection<String> languages = message.getBodyLanguages();
        assertIterableEquals(List.of(lang2, lang3), languages);

        var newMessage = StanzaBuilder.buildMessageFrom(message, (String) null)
                .clearBodies()
                .build();
        assertNull(newMessage.getBody());
    }

    @Test
    public void simpleMessageBodyTest() {
        Message message = StanzaBuilder.buildMessage()
                        .setBody("test")
                        .build();
        var bodies = message.getBodies();
        assertEquals(1, bodies.size());
        var body = bodies.iterator().next();
        assertEquals("test", body.getMessage());
        assertNull(body.getLanguage());

        message = StanzaBuilder.buildMessage().build();
        bodies = message.getBodies();
        assertEquals(0, bodies.size());


        message = StanzaBuilder.buildMessage()
                        .addBody("es", "test")
                        .build();
        bodies = message.getBodies();
        assertEquals(1, bodies.size());
        body = bodies.iterator().next();
        assertEquals("test", body.getMessage());
        assertEquals("es", body.getLanguage());
    }

    @Test
    public void setMessageThreadTest() throws IOException, SAXException {
        final String messageThread = "1234";

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message>")
                .append("<thread>")
                .append(messageThread)
                .append("</thread>")
                .append("</message>");
        String control = controlBuilder.toString();

        Message message = StanzaBuilder.buildMessage()
                        .setThread(messageThread)
                        .build();

        assertEquals(messageThread, message.getThread());
        assertXmlSimilar(control, message.toXML(StreamOpen.CLIENT_NAMESPACE).toString());
    }

    @Test
    public void messageXmlLangTest() throws IOException, SAXException {
        final String lang = "sp";

        StringBuilder controlBuilder = new StringBuilder();
        controlBuilder.append("<message")
                .append(" xml:lang=\"")
                .append(lang)
                .append("\">")
                .append("</message>");
        String control = controlBuilder.toString();

        Message message = StanzaBuilder.buildMessage()
                        .setLanguage(lang)
                        .build();

        assertXmlSimilar(control, message.toXML(StreamOpen.CLIENT_NAMESPACE).toString());
    }

    /**
     * Tests that only required characters are XML escaped in body.
     *
     * @see <a href="https://issues.igniterealtime.org/browse/SMACK-892">SMACK-892</a>
     */
    @Test
    public void escapeInBodyTest() {
        String theFive = "\"'<>&";
        Message.Body body = new Message.Body(null, theFive);

        assertEquals("<body xmlns='jabber:client'>\"'&lt;>&amp;</body>", body.toXML().toString());
    }

    @Test
    public void getBodyReturnsNoBodyTest() {
        var message = StanzaBuilder.buildMessage()
            .addBody("de", "Hallo, wie geht es dir?")
            .addBody("en", "Hello, how are you?")
            .build();
        // A null body is returned when no msg language is set
        assertNull(message.getBody());

        // But we still can request specifically a body by a lang
        var deBody = message.getBody("de");
        assertEquals("Hallo, wie geht es dir?", deBody);

        // message with lang specified will return a body for the leng
        message = StanzaBuilder.buildMessage()
                .setLanguage("de")
                .addBody("de", "Hallo, wie geht es dir?")
                .addBody("en", "Hello, how are you?")
                .build();
        assertEquals("Hallo, wie geht es dir?", message.getBody());

        // message with a lang but unexisting body with the lang again returns null
        message = StanzaBuilder.buildMessage()
                .setLanguage("es")
                .addBody("de", "Hallo, wie geht es dir?")
                .addBody("en", "Hello, how are you?")
                .build();
        assertNull(message.getBody());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void getBodyReturnsBodyViaStreamLangTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        // @formatter:off
        String streamWithMessage =
                        "<stream:stream xmlns:stream='http://etherx.jabber.org/streams' xml:lang='en' from='foo.im' id='my-stream-id' version='1.0' xmlns='jabber:client'>"
                        + "<message to='recipient@foo.im' from='sender@foo.im/res'>"
                        + "<body xml:lang='de'>Hallo, wie geht es dir?</body>"
                        + "<body xml:lang='en'>Hello, how are you?</body>"
                        + "</message>"
                        + "</stream:stream>"
                        ;
        // @formatter:on
        var stanzas = SmackTestUtil.parseStanzas(streamWithMessage, parserKind);
        assertEquals(1, stanzas.size());

        var message = assertInstanceOf(Message.class, stanzas.get(0));
        var body = message.getBody();
        assertNotNull(body);
        assertEquals("Hello, how are you?", body);
    }

    /*
     * Same as getBodyReturnsBodyViaStreamLangTest() but without xml:lang on <stream/>.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void getBodyReturnsBody(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        // @formatter:off
        String streamWithMessage =
                        "<stream:stream xmlns:stream='http://etherx.jabber.org/streams' from='foo.im' id='my-stream-id' version='1.0' xmlns='jabber:client'>"
                        + "<message to='recipient@foo.im' from='sender@foo.im/res'>"
                        + "<body xml:lang='de'>Hallo, wie geht es dir?</body>"
                        + "<body xml:lang='en'>Hello, how are you?</body>"
                        + "</message>"
                        + "</stream:stream>"
                        ;
        // @formatter:on
        var stanzas = SmackTestUtil.parseStanzas(streamWithMessage, parserKind);
        assertEquals(1, stanzas.size());

        var message = assertInstanceOf(Message.class, stanzas.get(0));
        // In this case, no xml:lang on the stream or the message and no explicit language argument provided to
        // getBody(), it is ambiguous which body we should return.
        var body = message.getBody();
        assertNull(body);
    }
}
