/*
 *
 * Copyright © 2014-2018 Florian Schmaus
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
package org.jivesoftware.smack.sm.provider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smack.packet.AbstractTextElement;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.StanzaErrorTextElement;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.parsing.SmackParsingException.RequiredAttributeMissingException;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckAnswer;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckRequest;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

public class ParseStreamManagement {

    public static Enabled enabled(XmlPullParser parser) throws XmlPullParserException, IOException {
        ParserUtils.assertAtStartTag(parser);
        final int initialDepth = parser.getDepth();
        boolean resume = ParserUtils.getBooleanAttribute(parser, "resume", false);
        String id = parser.getAttributeValue("", "id");
        String location = parser.getAttributeValue("", "location");
        int max = ParserUtils.getIntegerAttribute(parser, "max", -1);
        forwardToEndTag(parser, initialDepth);
        return new Enabled(id, resume, location, max);
    }

    public static Failed failed(XmlPullParser parser) throws XmlPullParserException, IOException {
        ParserUtils.assertAtStartTag(parser);
        final int initialDepth = parser.getDepth();
        Long handledCount = ParserUtils.getLongAttribute(parser, "h");
        StanzaError.Condition condition = null;
        List<StanzaErrorTextElement> textElements = new ArrayList<>(4);
        outerloop:
        while (true) {
            XmlPullParser.Event event = parser.next();
            switch (event) {
            case START_ELEMENT:
                // The condition and the texts are child elements of the failed element. Elements which are nested
                // deeper, for example within a child element of another namespace, must not be mistaken for them.
                if (parser.getDepth() != initialDepth + 1) {
                    break;
                }
                String name = parser.getName();
                String namespace = parser.getNamespace();
                if (StanzaError.ERROR_CONDITION_AND_TEXT_NAMESPACE.equals(namespace)) {
                    if (name.equals(AbstractTextElement.ELEMENT)) {
                        String lang = ParserUtils.getXmlLang(parser);
                        String text = parser.nextText();
                        StanzaErrorTextElement stanzaErrorTextElement = new StanzaErrorTextElement(text, lang);
                        textElements.add(stanzaErrorTextElement);
                    } else {
                        condition = StanzaError.Condition.fromString(name);
                    }
                }
                break;
            case END_ELEMENT:
                // Note that we do not compare the name of the element, as it may contain elements of the same name.
                if (parser.getDepth() == initialDepth) {
                    break outerloop;
                }
                break;
            default:
                // Catch all for incomplete switch (MissingCasesInEnumSwitch) statement.
                break;
            }
        }
        ParserUtils.assertAtEndTag(parser);
        return new Failed(condition, textElements, handledCount);
    }

    public static Resumed resumed(XmlPullParser parser)
                    throws XmlPullParserException, IOException, SmackParsingException {
        ParserUtils.assertAtStartTag(parser);
        final int initialDepth = parser.getDepth();
        long h = getRequiredHandledCount(parser);
        String previd = parser.getAttributeValue("", "previd");
        forwardToEndTag(parser, initialDepth);
        return new Resumed(h, previd);
    }

    public static AckAnswer ackAnswer(XmlPullParser parser)
                    throws XmlPullParserException, IOException, SmackParsingException {
        ParserUtils.assertAtStartTag(parser);
        final int initialDepth = parser.getDepth();
        long h = getRequiredHandledCount(parser);
        forwardToEndTag(parser, initialDepth);
        return new AckAnswer(h);
    }

    public static AckRequest ackRequest(XmlPullParser parser) throws XmlPullParserException, IOException {
        ParserUtils.assertAtStartTag(parser);
        final int initialDepth = parser.getDepth();
        forwardToEndTag(parser, initialDepth);
        return AckRequest.INSTANCE;
    }

    /**
     * Forward the parser to the end tag of the element which is parsed, skipping its content, if there is any. The
     * elements parsed here are not supposed to have content, but this must not be asserted: besides the nonzas sent
     * by the server, also child elements of stanzas, which are sent by arbitrary entities, are parsed here, as some
     * of the elements are registered as extension elements, for the results of requests which were issued inline with
     * SASL2 and Bind 2.
     *
     * @param parser the parser.
     * @param initialDepth the depth of the element which is parsed.
     * @throws XmlPullParserException if an error in the XML parser occurred.
     * @throws IOException if an I/O error occurred.
     */
    private static void forwardToEndTag(XmlPullParser parser, int initialDepth)
                    throws XmlPullParserException, IOException {
        ParserUtils.forwardToEndTagOfDepth(parser, initialDepth);
    }

    private static long getRequiredHandledCount(XmlPullParser parser) throws RequiredAttributeMissingException {
        Long handledCount = ParserUtils.getLongAttribute(parser, "h");
        if (handledCount == null) {
            throw new RequiredAttributeMissingException("h");
        }
        return handledCount;
    }
}
