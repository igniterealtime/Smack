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
package org.jivesoftware.smack.packet;

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import javax.xml.XMLConstants;
import javax.xml.namespace.QName;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.impl.JidCreate;

public class ErrorIqTest extends SmackTestSuite {

    /**
     * An IQ request whose child element is in no namespace. Such a child element can be parsed, but not serialized.
     */
    private static final String REQUEST_WITH_CHILD_IN_NO_NAMESPACE =
                    "<iq xmlns='jabber:client' type='get' id='r' from='x@y.example/z'>"
                    + "<x xmlns=''/>"
                    + "</iq>";

    private static final String REQUEST_WITH_CHILD_IN_NAMESPACE =
                    "<iq xmlns='jabber:client' type='get' id='r' from='x@y.example/z'>"
                    + "<x xmlns='urn:example:x'><y/></x>"
                    + "</iq>";

    private static final String ERROR_RESPONSE_WITHOUT_CHILD =
                    "<iq xmlns='jabber:client' to='x@y.example/z' id='r' type='error'>"
                    + "<error type='cancel'><service-unavailable xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></error>"
                    + "</iq>";

    private static IQ parseRequest(String xml, SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        Stanza stanza = PacketParserUtils.parseStanza(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
        return assertInstanceOf(IQ.class, stanza);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void errorResponseOmitsRequestChildInNoNamespace(SmackTestUtil.XmlPullParserKind parserKind)
                    throws Exception {
        IQ request = parseRequest(REQUEST_WITH_CHILD_IN_NO_NAMESPACE, parserKind);
        assertEquals(new QName("", "x"), request.getChildElementQName());

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        String xml = errorIq.toXML().toString();
        assertXmlSimilar(ERROR_RESPONSE_WITHOUT_CHILD, xml);
        // The XML of the error IQ if it is sent via a stream.
        String xmlInStream = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xmlInStream.contains("service-unavailable"), xmlInStream);

        assertEquals(IQ.Type.error, errorIq.getType());
        assertEquals("r", errorIq.getStanzaId());
        assertEquals(JidCreate.from("x@y.example/z"), errorIq.getTo());
        assertEquals(StanzaError.Condition.service_unavailable, errorIq.getError().getCondition());
        assertNull(errorIq.getChildElementQName());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void errorResponseKeepsRequestChildInNamespace(SmackTestUtil.XmlPullParserKind parserKind)
                    throws Exception {
        IQ request = parseRequest(REQUEST_WITH_CHILD_IN_NAMESPACE, parserKind);
        QName childElementQName = new QName("urn:example:x", "x");
        assertEquals(childElementQName, request.getChildElementQName());

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertEquals(IQ.Type.error, errorIq.getType());
        assertEquals("r", errorIq.getStanzaId());
        assertEquals(JidCreate.from("x@y.example/z"), errorIq.getTo());
        assertEquals(childElementQName, errorIq.getChildElementQName());

        for (String xml : new String[] {
                        errorIq.toXML().toString(),
                        errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString(),
        }) {
            assertTrue(xml.contains("service-unavailable"), xml);
            assertTrue(xml.contains("<x xmlns='urn:example:x'>"), xml);
            assertTrue(xml.contains("</x>"), xml);
        }
    }

    /**
     * The child element of the request is also omitted if the request fails to serialize it for another reason.
     */
    @Test
    public void errorResponseOmitsRequestChildWhichThrows() {
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                throw new IllegalStateException("Test");
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        String xml = errorIq.toXML().toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals(IQ.Type.error, errorIq.getType());
        assertEquals("r", errorIq.getStanzaId());
        assertNull(errorIq.getChildElementQName());
    }

    /**
     * The child element of the request is also omitted if it serializes to a part which is null. Such a part does not
     * cause an exception when it is appended, unless assertions are enabled. Depending on what consumes the parts
     * later, it is either written as the text "null" or causes an exception. This happens, for example, if the request
     * lacks an attribute which the element serializes unconditionally.
     */
    @Test
    public void errorResponseOmitsRequestChildWithNullPart() {
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.rightAngleBracket();
                xml.escape((String) null);
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * Like {@link #errorResponseOmitsRequestChildWithNullPart()}, but the part which is null is appended in a way which
     * is not guarded by an assertion. Hence this test covers what happens if assertions are disabled.
     */
    @Test
    public void errorResponseOmitsRequestChildWithNullPartWhichIsNotAsserted() {
        final CharSequence nullSubSequence = new CharSequence() {
            @Override
            public int length() {
                return 0;
            }

            @Override
            public char charAt(int index) {
                throw new IndexOutOfBoundsException();
            }

            @Override
            public CharSequence subSequence(int start, int end) {
                return null;
            }

            @Override
            public String toString() {
                return "";
            }
        };
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.rightAngleBracket();
                xml.append(nullSubSequence, 0, 0);
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * The child element of the request is also omitted if it only fails to serialize once its parts are consumed.
     */
    @Test
    public void errorResponseOmitsRequestChildWhichThrowsWhenConsumed() {
        final CharSequence throwingPart = new CharSequence() {
            @Override
            public int length() {
                throw new IllegalStateException("Test");
            }

            @Override
            public char charAt(int index) {
                throw new IllegalStateException("Test");
            }

            @Override
            public CharSequence subSequence(int start, int end) {
                throw new IllegalStateException("Test");
            }

            @Override
            public String toString() {
                throw new IllegalStateException("Test");
            }
        };
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.rightAngleBracket();
                xml.append(throwingPart);
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * The namespace of the child element of the request is chosen by the sender of the request. It has to be escaped
     * when it is included in the error response. Otherwise the error response is not well-formed, or, even worse,
     * consists of further elements chosen by the sender of the request, which the connection would send as its own.
     *
     * @param parserKind the parser kind.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void errorResponseEscapesNamespaceOfRequestChild(SmackTestUtil.XmlPullParserKind parserKind)
                    throws Exception {
        List<String> namespaces = Arrays.asList(
                        "a'b",
                        "a&b<c>d\"e",
                        "a'/></iq><message to='victim@example.org'><body>injected</body></message>"
                                        + "<iq type='error' id='z'><x xmlns='b");
        for (String namespace : namespaces) {
            String requestXml = "<iq xmlns='jabber:client' type='get' id='r' from='x@y.example/z'>"
                            + "<x xmlns='" + StringUtils.escapeForXmlAttributeApos(namespace) + "'/>"
                            + "</iq>";
            IQ request = parseRequest(requestXml, parserKind);
            assertEquals(new QName(namespace, "x"), request.getChildElementQName());

            ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);
            String errorIqXml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();

            // Parse the error response as part of a stream, to determine the elements it consists of.
            XmlPullParser parser = SmackTestUtil.getParserFor(
                            "<stream xmlns='jabber:client'>" + errorIqXml + "</stream>", parserKind);
            final int streamDepth = parser.getDepth();
            List<String> streamElements = new ArrayList<>();
            String childNamespace = null;
            XmlPullParser.Event event;
            while ((event = parser.next()) != XmlPullParser.Event.END_DOCUMENT) {
                if (event != XmlPullParser.Event.START_ELEMENT) {
                    continue;
                }
                if (parser.getDepth() == streamDepth + 1) {
                    streamElements.add(parser.getName());
                } else if (parser.getDepth() == streamDepth + 2 && parser.getName().equals("x")) {
                    childNamespace = parser.getNamespace();
                }
            }

            assertEquals(Collections.singletonList("iq"), streamElements, errorIqXml);
            assertEquals(namespace, childNamespace, errorIqXml);
        }
    }

    /**
     * Not every element escapes all the values it serializes. If the XML of the child element of the request ends the
     * child element and the IQ early, and continues with further elements, then the connection would send those
     * elements as its own. Such a child element must not be included in the error response.
     */
    @Test
    public void errorResponseOmitsRequestChildWhichSerializesToFurtherElements() {
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.rightAngleBracket();
                // What an element which does not escape a value chosen by the sender of the request appends.
                xml.append("</x></iq>"
                                + "<message to='victim@example.org'><body>injected</body></message>"
                                + "<iq type='error' id='z'><x xmlns='urn:example:x'>");
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertTrue(!xml.contains("injected"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * The child element of the request is also omitted if its XML is not well-formed, since a server closes a stream
     * which is not well-formed.
     */
    @Test
    public void errorResponseOmitsRequestChildWhichIsNotWellFormed() {
        IQ request = new IQ("x", "urn:example:x") {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.rightAngleBracket();
                xml.append("<y attribute='a'b'/>");
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * The reserved namespaces must not be declared, which not every parser enforces. Hence a child element in such a
     * namespace is not included in the error response.
     */
    @Test
    public void errorResponseOmitsRequestChildInReservedNamespace() {
        IQ request = new IQ("x", XMLConstants.XML_NS_URI) {
            @Override
            protected IQChildElementXmlStringBuilder getIQChildElementBuilder(IQChildElementXmlStringBuilder xml) {
                xml.setEmptyElement();
                return xml;
            }
        };
        request.setStanzaId("r");

        ErrorIQ errorIq = IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable);

        assertNull(errorIq.getChildElementQName());
        String xml = errorIq.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
        assertTrue(xml.contains("service-unavailable"), xml);
        assertEquals("r", errorIq.getStanzaId());
    }

    /**
     * A connection answers a request for which no IQ request handler is registered with an error IQ. The connection
     * must be able to serialize this error IQ, even if it could not serialize the child element of the request.
     *
     * @param parserKind the parser kind.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    @Timeout(120)
    public void connectionRepliesToUnhandledRequestWithChildInNoNamespace(SmackTestUtil.XmlPullParserKind parserKind)
                    throws Exception {
        IQ request = parseRequest(REQUEST_WITH_CHILD_IN_NO_NAMESPACE, parserKind);

        DummyConnection connection = DummyConnection.newConnectedDummyConnection();
        try {
            connection.processStanza(request);

            // The reply is sent asynchronously, and it is not necessarily the first element the connection sends.
            IQ reply = null;
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (reply == null && System.nanoTime() < deadline) {
                TopLevelStreamElement sentElement = connection.getSentPacket(1);
                if (sentElement instanceof IQ) {
                    reply = (IQ) sentElement;
                }
            }
            assertNotNull(reply, "The connection did not reply to the request");

            assertEquals(IQ.Type.error, reply.getType());
            assertEquals("r", reply.getStanzaId());
            assertEquals(JidCreate.from("x@y.example/z"), reply.getTo());
            // DummyConnection does not serialize what it sends.
            String xml = reply.toXML(StreamOpen.CLIENT_NAMESPACE).toString();
            assertTrue(xml.contains("service-unavailable"), xml);
        } finally {
            connection.disconnect();
        }
    }

    @Test
    public void builderDoesNotAffectTypeOfOtherIqs() {
        StanzaError error = StanzaError.getBuilder(StanzaError.Condition.bad_request).build();
        ErrorIQ errorIq = ErrorIQ.builder(error).build();
        assertEquals(IQ.Type.error, errorIq.getType());

        // Must use the constructor of IQ which is not given any IqData.
        IQ otherIq = new SimpleIQ("test", "urn:example:test") {
        };
        assertEquals(IQ.Type.get, otherIq.getType());
    }
}
