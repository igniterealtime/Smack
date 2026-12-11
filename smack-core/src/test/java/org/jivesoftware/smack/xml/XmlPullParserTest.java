/*
 *
 * Copyright 2019-2021 Florian Schmaus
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
package org.jivesoftware.smack.xml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

import javax.xml.XMLConstants;
import javax.xml.namespace.QName;

import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.ParserUtils;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class XmlPullParserTest {

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testSimpleEmptyElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        Reader reader = new StringReader("<empty-element/>");
        XmlPullParser parser = parserKind.factory.newXmlPullParser(reader);

        assertEquals(XmlPullParser.Event.START_DOCUMENT, parser.getEventType());
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        QName qname = parser.getQName();
        assertEquals(qname.getLocalPart(), "empty-element");
        assertEquals(qname.getPrefix(), XMLConstants.DEFAULT_NS_PREFIX);
        assertEquals(qname.getNamespaceURI(), XMLConstants.NULL_NS_URI);
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertEquals(XmlPullParser.Event.END_DOCUMENT, parser.next());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testQNameSimpleElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String simpleElement = "<outer-element xmlns='outer-namespace'><inner-element/></outer-element>";
        XmlPullParser parser = SmackTestUtil.getParserFor(simpleElement, parserKind);
        QName qname = parser.getQName();
        assertEquals("outer-element", qname.getLocalPart());
        assertEquals("outer-namespace", qname.getNamespaceURI());
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        qname = parser.getQName();
        assertEquals("inner-element", qname.getLocalPart());
        assertEquals("outer-namespace", qname.getNamespaceURI());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testQNamePrefixElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String prefixElement = "<outer-element xmlns='outer-namespace' xmlns:inner-prefix='inner-namespace'><inner-prefix:inner-element></outer-element>";
        XmlPullParser parser = SmackTestUtil.getParserFor(prefixElement, parserKind);
        QName qname = parser.getQName();
        assertEquals("outer-element", qname.getLocalPart());
        assertEquals("outer-namespace", qname.getNamespaceURI());
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        qname = parser.getQName();
        assertEquals("inner-element", qname.getLocalPart());
        assertEquals("inner-namespace", qname.getNamespaceURI());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testAttributesElementWithOneAttribute(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String elementWithOneAttribute = "<element attribute-one='attribute-one-value'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(elementWithOneAttribute, parserKind);
        assertAttributeHolds(parser, 0, "attribute-one", "", "");
        assertThrows(NullPointerException.class, () ->
            assertAttributeHolds(parser, 1, "attribute-one", "", ""));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testAttributesNamespacedElementWithOneAttribute(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String namespacedElementWithOneAttribute = "<element xmlns='element-namespace' attribute-one='attribute-one-value'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(namespacedElementWithOneAttribute, parserKind);
        assertAttributeHolds(parser, 0, "attribute-one", "", "");
        assertThrows(NullPointerException.class, () ->
            assertAttributeHolds(parser, 1, "attribute-one", "", ""));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testAttributesNamespacedElementWithOneNamespacedAttribute(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String namespacedElementWithOneNamespacedAttribute = "<element xmlns='element-namespace' xmlns:attribute-namespace='attribute-namespace-value' attribute-namespace:attribute-one='attribute-one-value'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(namespacedElementWithOneNamespacedAttribute, parserKind);
        assertAttributeHolds(parser, 0, "attribute-one", "attribute-namespace", "attribute-namespace-value");
        assertThrows(NullPointerException.class, () ->
            assertAttributeHolds(parser, 1, "attribute-one", "", ""));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNamespacedAttributes(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<element xmlns:attr='attribute-namespace' attr:attributeOneName='attributeOneValue'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);
        assertEquals(1, parser.getAttributeCount());

        assertEquals("attributeOneName", parser.getAttributeName(0));
        assertEquals("attr", parser.getAttributePrefix(0));
        assertEquals("attribute-namespace", parser.getAttributeNamespace(0));
        QName attributeZeroQname = parser.getAttributeQName(0);
        assertEquals("attributeOneName", attributeZeroQname.getLocalPart());
        assertEquals("attr", attributeZeroQname.getPrefix());
        assertEquals("attribute-namespace", attributeZeroQname.getNamespaceURI());

        // Test how parser handle non-existent attributes.
        assertNull(parser.getAttributeName(1));
        assertNull(parser.getAttributePrefix(1));
        assertNull(parser.getAttributeNamespace(1));
        QName attributeOneQname = parser.getAttributeQName(1);
        assertNull(attributeOneQname);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testAttributeType(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<element xmlns:attr='attribute-namespace' attr:attributeOneName='attributeOneValue'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);

        assertEquals("CDATA", parser.getAttributeType(0));

        assertNull(parser.getAttributeType(1));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextText(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        XmlPullParser parser;

        String simpleElement = "<element>Element text</element>";
        parser = SmackTestUtil.getParserFor(simpleElement, parserKind);
        assertEquals("Element text", parser.nextText());

        String complexElement = "<outer-elment><element1>Element 1 &apos; text</element1><element2>Element 2 text</element2></outer-element>";
        parser = SmackTestUtil.getParserFor(complexElement, parserKind);
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("element1", parser.getName());
        assertEquals(0, parser.getAttributeCount());
        assertEquals("Element 1 ' text", parser.nextText());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("element2", parser.getName());
        assertEquals(0, parser.getAttributeCount());
        assertEquals("Element 2 text", parser.nextText());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextMixedContent(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<element>Mixed content element text<inner-element>Inner element text</inner-element></element>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);
        assertThrows(XmlPullParserException.class, () -> parser.nextText());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextOnEndElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<element>Element text</element>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.getEventType());
        assertEquals(XmlPullParser.Event.TEXT_CHARACTERS, parser.next());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertThrows(XmlPullParserException.class, () -> parser.nextText());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextOnEmptyElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String[] emptyElementStream = Stream.of("<e/>", "<e></e>").toArray(String[]::new);
        for (String emptyElement : emptyElementStream) {
            XmlPullParser parser = SmackTestUtil.getParserFor(emptyElement, parserKind);
            assertEquals(XmlPullParser.Event.START_ELEMENT, parser.getEventType());
            assertEquals("", parser.nextText());
            assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
            assertEquals(1, parser.getDepth());
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextOnWhitespaceOnlyElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<e>  \n </e>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);
        assertEquals("  \n ", parser.nextText());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals(1, parser.getDepth());
    }

    /**
     * Character data, CDATA sections and character and predefined entity references form the text of an element, while
     * comments and processing instructions are not part of it.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextCdataCommentProcessingInstructionAndReferences(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<outer><e>a<![CDATA[<b>&]]>c<!-- x -->d<?pi y?>e&amp;&#65;</e><sibling>s</sibling></outer>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("e", parser.getName());
        final int elementDepth = parser.getDepth();
        assertEquals(2, elementDepth);

        assertEquals("a<b>&cde&A", parser.nextText());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals("e", parser.getName());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(elementDepth, parser.getDepth());
        assertEquals("s", parser.nextText());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertEquals("outer", parser.getName());
        assertEquals(elementDepth - 1, parser.getDepth());
    }

    /**
     * If nextText() fails because the element has a child element, then the parser is on the start tag of this child
     * element, and its depth has to reflect that. Otherwise the remainder of the element can not be skipped based on
     * the depth.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testDepthAfterNextTextEncounteredChildElement(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<outer><element>t<child><x/></child></element><sibling/></outer>";
        assertDepthAfterNextTextEncounteredChildElement(xml, parserKind);
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testDepthAfterNextTextEncounteredChildElementAfterComment(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<outer><element><!-- comment --><child><x/></child></element><sibling/></outer>";
        assertDepthAfterNextTextEncounteredChildElement(xml, parserKind);
    }

    private static void assertDepthAfterNextTextEncounteredChildElement(String xml,
                    SmackTestUtil.XmlPullParserKind parserKind) throws XmlPullParserException, IOException {
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("element", parser.getName());
        final int elementDepth = parser.getDepth();
        assertEquals(2, elementDepth);

        assertThrows(XmlPullParserException.class, () -> parser.nextText());
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.getEventType());
        assertEquals("child", parser.getName());
        assertEquals(elementDepth + 1, parser.getDepth());

        ParserUtils.forwardToEndTagOfDepth(parser, elementDepth);
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals("element", parser.getName());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertEquals("outer", parser.getName());
        assertEquals(elementDepth - 1, parser.getDepth());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextUnresolvedEntityReference(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String element = "<e>x&foo;y</e>";
        XmlPullParser parser = SmackTestUtil.getParserFor(element, parserKind);
        assertThrows(XmlPullParserException.class, () -> parser.nextText());
    }

    /**
     * Invoking nextText() while the parser is not on a start tag fails without moving the parser.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testNextTextNotOnStartElementDoesNotMoveParser(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<outer><element>Element text</element><sibling/></outer>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        final int elementDepth = parser.getDepth();

        assertEquals(XmlPullParser.Event.TEXT_CHARACTERS, parser.next());
        assertThrows(XmlPullParserException.class, () -> parser.nextText());
        assertEquals(XmlPullParser.Event.TEXT_CHARACTERS, parser.getEventType());
        assertEquals("Element text", parser.getText());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());
        assertThrows(XmlPullParserException.class, () -> parser.nextText());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.getEventType());
        assertEquals("element", parser.getName());
        assertEquals(elementDepth, parser.getDepth());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(elementDepth, parser.getDepth());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testGetNamespace(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        String xml = "<foo:bar xmlns='namespace' xmlns:foo='foo-namespace'/>";
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);

        String parsedName = parser.getName();
        assertEquals("bar", parsedName);

        String parsedPrefix = parser.getPrefix();
        assertEquals("foo", parsedPrefix);

        String parsedPrefixNamespace = parser.getNamespace(parsedPrefix);
        assertEquals("foo-namespace", parsedPrefixNamespace);

        String parsedNamespace = parser.getNamespace();
        assertEquals("foo-namespace", parsedNamespace);

        List<Function<XmlPullParser, String>>  defaultNamespaceRetrievers = new ArrayList<>();
        defaultNamespaceRetrievers.add(p -> p.getNamespace(null));
        defaultNamespaceRetrievers.add(p -> p.getDefaultNamespace());
        for (Function<XmlPullParser, String> defaultNamespaceRetriever : defaultNamespaceRetrievers) {
            String defaultNamespace = defaultNamespaceRetriever.apply(parser);
            assertEquals("namespace", defaultNamespace);
        }
    }

    /**
     * The number of references to the predefined entities within a document must not be limited: with some connection
     * types, the document is the whole stream. The StAX parser of the JDK limits it to 100000 by default since Java 24.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testManyPredefinedEntityReferences(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        final int elements = 120;
        final int referencesPerElement = 1000;
        StringBuilder xml = new StringBuilder("<outer>");
        for (int i = 0; i < elements; i++) {
            // References within an attribute value and within the text of an element.
            xml.append("<element attribute='");
            for (int j = 0; j < referencesPerElement / 2; j++) {
                xml.append("&apos;");
            }
            xml.append("'>");
            for (int j = 0; j < referencesPerElement / 2; j++) {
                xml.append("&amp;");
            }
            xml.append("</element>");
        }
        xml.append("</outer>");

        XmlPullParser parser = SmackTestUtil.getParserFor(xml.toString(), parserKind);
        int parsedElements = 0;
        while (parser.next() == XmlPullParser.Event.START_ELEMENT) {
            assertEquals("element", parser.getName());
            assertEquals(referencesPerElement / 2, parser.getAttributeValue(0).length());
            assertEquals(referencesPerElement / 2, parser.nextText().length());
            parsedElements++;
        }
        assertEquals(elements, parsedElements);
        assertEquals("outer", parser.getName());
    }

    /**
     * The length of a name and the number of attributes of an element must not be limited by the parser: the parser
     * may not be usable any more after such a limit was exceeded. The StAX parser of the JDK limits the length of a
     * name to 1000, and the number of attributes to 10000, or to 200 since Java 24, by default.
     *
     * @param parserKind the kind of the parser.
     * @throws XmlPullParserException if the parser fails.
     * @throws IOException if an I/O error occurs.
     */
    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void testLongNamesAndManyAttributes(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException {
        final int nameLength = 5000;
        final int attributeCount = 12000;
        StringBuilder longNameBuilder = new StringBuilder(nameLength);
        for (int i = 0; i < nameLength; i++) {
            longNameBuilder.append('n');
        }
        final String longName = longNameBuilder.toString();

        StringBuilder xml = new StringBuilder("<outer>");
        xml.append('<').append(longName).append("/>");
        xml.append("<attribute ").append(longName).append("='value'/>");
        xml.append("<namespace xmlns='").append(longName).append("'/>");
        xml.append("<attributes");
        for (int i = 0; i < attributeCount; i++) {
            xml.append(" a").append(i).append("='v'");
        }
        xml.append("/>");
        xml.append("<sibling/>");
        xml.append("</outer>");

        XmlPullParser parser = SmackTestUtil.getParserFor(xml.toString(), parserKind);
        final int outerDepth = parser.getDepth();

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals(longName, parser.getName());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("attribute", parser.getName());
        assertEquals(longName, parser.getAttributeName(0));
        assertEquals("value", parser.getAttributeValue(0));
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("namespace", parser.getName());
        assertEquals(longName, parser.getNamespace());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("attributes", parser.getName());
        assertEquals(attributeCount, parser.getAttributeCount());
        assertEquals(XmlPullParser.Event.END_ELEMENT, parser.next());

        assertEquals(XmlPullParser.Event.START_ELEMENT, parser.next());
        assertEquals("sibling", parser.getName());
        assertEquals(outerDepth + 1, parser.getDepth());
    }

    private static void assertAttributeHolds(XmlPullParser parser, int attributeIndex, String expectedLocalpart,
                    String expectedPrefix, String expectedNamespace) {
        QName qname = parser.getAttributeQName(attributeIndex);
        String qnameNamespaceUri = qname.getNamespaceURI();

        assertEquals(expectedLocalpart, qname.getLocalPart());
        assertEquals(expectedPrefix, qname.getPrefix());
        assertEquals(expectedNamespace, qnameNamespaceUri);

        assertEquals(qname.getLocalPart(), parser.getAttributeName(attributeIndex));
        assertEquals(qname.getPrefix(), parser.getAttributePrefix(attributeIndex));

        final String expectedGetAttributeNamespace;
        if (qnameNamespaceUri.equals(XMLConstants.NULL_NS_URI)) {
            expectedGetAttributeNamespace = null;
        }
        else {
            expectedGetAttributeNamespace = qnameNamespaceUri;
        }
        assertEquals(expectedGetAttributeNamespace, parser.getAttributeNamespace(attributeIndex));
    }
}
