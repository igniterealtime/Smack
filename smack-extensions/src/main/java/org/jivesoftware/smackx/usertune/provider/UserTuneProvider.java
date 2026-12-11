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
package org.jivesoftware.smackx.usertune.provider;

import java.io.IOException;
import java.net.URI;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.usertune.element.UserTuneElement;

import org.jxmpp.JxmppContext;

/**
 * This is the Provider Class for {@link UserTuneElement}.
 */
public class UserTuneProvider extends ExtensionElementProvider<UserTuneElement> {

    public static final UserTuneProvider INSTANCE = new UserTuneProvider();

    @Override
    public UserTuneElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
            throws XmlPullParserException, IOException, SmackParsingException {

        UserTuneElement.Builder builder = UserTuneElement.getBuilder();
        outerloop: while (true) {
            XmlPullParser.Event event = parser.next();
            switch (event) {
            case START_ELEMENT:
                if (!UserTuneElement.NAMESPACE.equals(parser.getNamespace())) {
                    // Skip the whole element, as the names below are only defined for the user tune namespace.
                    ParserUtils.forwardToEndTagOfDepth(parser, parser.getDepth());
                    break;
                }
                String name = parser.getName();
                switch (name) {
                case "artist":
                    builder.setArtist(parser.nextText());
                    break;
                case "length":
                    builder.setLength(ParserUtils.getIntegerFromNextText(parser));
                    break;
                case "rating":
                    builder.setRating(ParserUtils.getIntegerFromNextText(parser));
                    break;
                case "source":
                    builder.setSource(parser.nextText());
                    break;
                case "title":
                    builder.setTitle(parser.nextText());
                    break;
                case "track":
                    builder.setTrack(parser.nextText());
                    break;
                case "uri":
                    URI uri = ParserUtils.getUriFromNextText(parser);
                    builder.setUri(uri);
                    break;
                default:
                    // Skip the unknown element together with its content, so that its child elements are not
                    // mistaken for child elements of the tune element.
                    ParserUtils.forwardToEndTagOfDepth(parser, parser.getDepth());
                    break;
                }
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
        return builder.build();
    }
}
