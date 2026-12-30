/*
 *
 * Copyright 2018-2019 Paul Schaub.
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
package org.jivesoftware.smackx.ox.provider;

import java.io.IOException;
import java.text.ParseException;
import java.util.Date;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.PubkeyElement;

import org.jxmpp.JxmppContext;

/**
 * {@link ExtensionElementProvider} implementation for the {@link PubkeyElement}.
 */
public class PubkeyElementProvider extends ExtensionElementProvider<PubkeyElement> {

    public static final PubkeyElementProvider INSTANCE = new PubkeyElementProvider();

    @Override
    public PubkeyElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
                    throws XmlPullParserException, IOException, ParseException {
        String dateString = parser.getAttributeValue(null, PubkeyElement.ATTR_DATE);
        // The attribute was removed in version 0.5.0 of XEP-0373, hence an invalid date is not a reason to reject the key.
        Date date = PublicKeysListElementProvider.parseDateOrNull(dateString);
        PubkeyElement.PubkeyDataElement pubkeyDataElement = null;
        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                int childDepth = parser.getDepth();
                if (PubkeyElement.PubkeyDataElement.ELEMENT.equals(parser.getName())
                                && PubkeyElement.NAMESPACE.equals(parser.getNamespace())) {
                    try {
                        pubkeyDataElement = new PubkeyElement.PubkeyDataElement(parser.nextText());
                    } catch (XmlPullParserException e) {
                        if (parser.getDepth() == childDepth) {
                            throw e;
                        }
                        // The parser is at the start tag of a child element of <data/>. Ignore such a <data/>.
                    }
                }
                ParserUtils.forwardToEndTagOfDepth(parser, childDepth);
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == initialDepth) {
                break;
            }
        }

        if (pubkeyDataElement == null) {
            // An exception would cost the whole response of the server. Whoever uses the key has to handle malformed ones anyway.
            pubkeyDataElement = new PubkeyElement.PubkeyDataElement("");
        }
        return new PubkeyElement(pubkeyDataElement, date);
    }
}
