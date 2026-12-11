/*
 *
 * Copyright 2026 Edward Tie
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
package org.jivesoftware.smackx.rtt.provider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.StandardExtensionElementProvider;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.rtt.packet.RttElement;
import org.jivesoftware.smackx.rtt.packet.RttElement.Action;
import org.jivesoftware.smackx.rtt.packet.RttElement.Event;

import org.jxmpp.JxmppContext;

/** Parses the XEP-0301 message extension. */
public final class RttProvider extends ExtensionElementProvider<XmlElement> {

    @Override
    public XmlElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
            JxmppContext jxmppContext) throws IOException, XmlPullParserException {
        Event event = Event.fromXml(parser.getAttributeValue("event"));
        String sequenceAttribute = parser.getAttributeValue("seq");
        Integer sequence;
        try {
            sequence = nonNegativeInteger(sequenceAttribute);
        } catch (IllegalArgumentException e) {
            sequence = null;
        }
        if (event == null || sequence == null) {
            // Leave an unsupported or malformed extension opaque so the final body remains available.
            return StandardExtensionElementProvider.INSTANCE.parse(parser, initialDepth, xmlEnvironment, jxmppContext);
        }

        String id = parser.getAttributeValue("id");
        List<Action> actions = new ArrayList<>();
        boolean malformed = false;
        while (true) {
            switch (parser.next()) {
            case START_ELEMENT:
                int actionDepth = parser.getDepth();
                if (RttElement.NAMESPACE.equals(parser.getNamespace())) {
                    try {
                        Action action = parseAction(parser);
                        if (action != null) {
                            actions.add(action);
                        }
                    } catch (IllegalArgumentException e) {
                        malformed = true;
                    }
                }
                ParserUtils.forwardToEndTagOfDepth(parser, actionDepth);
                break;
            case END_ELEMENT:
                if (parser.getDepth() == initialDepth) {
                    if (malformed || ((event == Event.init || event == Event.cancel) && !actions.isEmpty())) {
                        return StandardExtensionElement.builder(RttElement.ELEMENT, RttElement.NAMESPACE).build();
                    }
                    return new RttElement(sequence, event, id, actions);
                }
                break;
            default:
                break;
            }
        }
    }

    private static Action parseAction(XmlPullParser parser) throws IOException, XmlPullParserException {
        switch (parser.getName()) {
        case "t":
            String insertPosition = parser.getAttributeValue("p");
            return Action.insert(insertPosition == null ? null : clippedActionAttribute(insertPosition), readInsertText(parser));
        case "e":
            String erasePosition = parser.getAttributeValue("p");
            String count = parser.getAttributeValue("n");
            return Action.erase(erasePosition == null ? null : clippedActionAttribute(erasePosition),
                    count == null ? 1 : clippedActionAttribute(count));
        case "w":
            return Action.waitFor(clippedActionAttribute(parser.getAttributeValue("n")));
        default:
            return null;
        }
    }

    private static String readInsertText(XmlPullParser parser) throws IOException, XmlPullParserException {
        StringBuilder text = new StringBuilder();
        while (true) {
            switch (parser.next()) {
            case TEXT_CHARACTERS:
                text.append(parser.getText());
                break;
            case END_ELEMENT:
                return text.toString();
            case START_ELEMENT:
                throw new IllegalArgumentException("Unexpected element inside an RTT text action");
            default:
                break;
            }
        }
    }

    private static int clippedActionAttribute(String value) {
        return Math.max(0, Integer.parseInt(value));
    }

    private static int nonNegativeInteger(String value) {
        int result = Integer.parseInt(value);
        if (result < 0) {
            throw new IllegalArgumentException("Negative RTT attribute");
        }
        return result;
    }
}
