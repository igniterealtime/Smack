/*
 *
 * Copyright 2017-2025 Florian Schmaus, 2018 Paul Schaub.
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
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.StreamOpen;
import org.jivesoftware.smack.packet.XmlElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.provider.BodyElementProvider;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.element.CryptElement;
import org.jivesoftware.smackx.ox.element.EncryptedOpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpContentElement;
import org.jivesoftware.smackx.ox.element.OpenPgpElement;
import org.jivesoftware.smackx.ox.element.SignElement;
import org.jivesoftware.smackx.ox.element.SigncryptElement;

import org.jxmpp.JxmppContext;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Abstract {@link ExtensionElementProvider} implementation for the also abstract {@link OpenPgpContentElement}.
 *
 * @param <O> Specialized subclass of {@link OpenPgpContentElement}.
 */
public abstract class OpenPgpContentElementProvider<O extends OpenPgpContentElement> extends ExtensionElementProvider<O> {

    private static final Logger LOGGER = Logger.getLogger(OpenPgpContentElementProvider.class.getName());

    private static final BodyElementProvider BODY_ELEMENT_PROVIDER = new BodyElementProvider();

    /**
     * Parse the content of an OpenPGP message. As required by XEP-0373 § 3.1, it must be exactly one content element, followed by
     * nothing but whitespace.
     *
     * @param element the XML representation of the content element.
     * @return the content element.
     * @throws XmlPullParserException if this is not exactly one valid content element.
     * @throws IOException if the parser encounters an error.
     */
    public static OpenPgpContentElement parseOpenPgpContentElement(String element)
            throws XmlPullParserException, IOException {
        XmlPullParser parser;
        try {
            parser = PacketParserUtils.getParserFor(element);
        } catch (RuntimeException e) {
            // For example if there is no element at all.
            throw new XmlPullParserException(e);
        }
        OpenPgpContentElement contentElement = parseOpenPgpContentElement(parser);
        if (!isSingleElement(element)) {
            throw new XmlPullParserException("There is something behind the content element");
        }
        return contentElement;
    }

    /**
     * Check that nothing but whitespace follows the root element. This does not ask the parser for what follows it, because not
     * all parsers report everything that they find there.
     *
     * @param element the XML, whose root element was already parsed successfully and is not empty.
     * @return <code>true</code> if the end tag of the root element is the last thing in the XML, except for whitespace.
     */
    private static boolean isSingleElement(String element) {
        int lastEndTag = element.lastIndexOf("</");
        int end = element.indexOf('>', lastEndTag);
        if (lastEndTag < 0 || end < 0 || !StringUtils.deleteXmlWhitespace(element.substring(end + 1)).isEmpty()) {
            return false;
        }

        // Without this end tag, the root element must not end. Otherwise it ended before, and this one belongs to something else.
        try {
            XmlPullParser parser = PacketParserUtils.getParserFor(element.substring(0, lastEndTag));
            int rootDepth = parser.getDepth();
            XmlPullParser.Event event;
            do {
                event = parser.next();
                if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == rootDepth) {
                    return false;
                }
            } while (event != XmlPullParser.Event.END_DOCUMENT);
        } catch (XmlPullParserException | IOException | RuntimeException e) {
            // The parser reports that the root element is not terminated.
            LOGGER.log(Level.FINEST, "Reached the end of the content element");
        }
        return true;
    }

    public static OpenPgpContentElement parseOpenPgpContentElement(XmlPullParser parser)
            throws  XmlPullParserException {
        try {
            if (!OpenPgpElement.NAMESPACE.equals(parser.getNamespace())) {
                throw new XmlPullParserException("Expected an element in the namespace " + OpenPgpElement.NAMESPACE
                        + ", but got " + parser.getNamespace());
            }
            switch (parser.getName()) {
                case SigncryptElement.ELEMENT:
                    return SigncryptElementProvider.INSTANCE.parse(parser);
                case SignElement.ELEMENT:
                    return SignElementProvider.INSTANCE.parse(parser);
                case CryptElement.ELEMENT:
                    return CryptElementProvider.INSTANCE.parse(parser);
                default: throw new XmlPullParserException("Expected <crypt/>, <sign/> or <signcrypt/> element, " +
                        "but got neither of them.");
            }
        } catch (IOException | SmackParsingException | RuntimeException e) {
            throw new XmlPullParserException(e);
        }
    }

    @Override
    public abstract O parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
                    throws XmlPullParserException, IOException, SmackParsingException, ParseException;

    protected static OpenPgpContentElementData parseOpenPgpContentElementData(XmlPullParser parser, int initialDepth)
            throws XmlPullParserException, IOException, SmackParsingException, ParseException {
        Set<Jid> to = new HashSet<>();
        Date timestamp = null;
        String rpad = null;
        List<XmlElement> payload = null;

        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                int childDepth = parser.getDepth();
                if (OpenPgpElement.NAMESPACE.equals(parser.getNamespace())) {
                    switch (parser.getName()) {
                        case OpenPgpContentElement.ELEM_TIME:
                            throwIfRepeated(timestamp, OpenPgpContentElement.ELEM_TIME);
                            String stamp = getRequiredAttribute(parser, OpenPgpContentElement.ATTR_STAMP);
                            timestamp = ParserUtils.getDateFromXep82String(stamp);
                            break;

                        case OpenPgpContentElement.ELEM_TO:
                            String jid = getRequiredAttribute(parser, OpenPgpContentElement.ATTR_JID);
                            to.add(JidCreate.bareFrom(jid));
                            break;

                        case EncryptedOpenPgpContentElement.ELEM_RPAD:
                            throwIfRepeated(rpad, EncryptedOpenPgpContentElement.ELEM_RPAD);
                            rpad = parser.nextText();
                            break;

                        case OpenPgpContentElement.ELEM_PAYLOAD:
                            throwIfRepeated(payload, OpenPgpContentElement.ELEM_PAYLOAD);
                            payload = new ArrayList<>();
                            parsePayload(parser, childDepth, payload);
                            break;
                    }
                }
                ParserUtils.forwardToEndTagOfDepth(parser, childDepth);
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == initialDepth) {
                break;
            }
        }

        if (timestamp == null) {
            throw new SmackParsingException("The <" + OpenPgpContentElement.ELEM_TIME + "/> element is missing");
        }
        if (payload == null) {
            throw new SmackParsingException("The <" + OpenPgpContentElement.ELEM_PAYLOAD + "/> element is missing");
        }

        return new OpenPgpContentElementData(to, timestamp, rpad, payload);
    }

    /**
     * XEP-0373 § 3.1 allows only one of those elements. The user would not notice if one of them is ignored, or if several of
     * them are merged, although the sender signed something else.
     *
     * @param previous what was parsed from the previous element, or <code>null</code> if there was none.
     * @param elementName the name of the element.
     * @throws SmackParsingException if there was a previous element.
     */
    private static void throwIfRepeated(Object previous, String elementName) throws SmackParsingException {
        if (previous != null) {
            throw new SmackParsingException("There is more than one <" + elementName + "/> element");
        }
    }

    private static void parsePayload(XmlPullParser parser, int payloadDepth, List<XmlElement> payload)
            throws XmlPullParserException, IOException, SmackParsingException {
        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                String name = parser.getName();
                String namespace = parser.getNamespace();

                // Not every provider returns an ExtensionElement, even if the return type of getExtensionProvider()
                // claims so.
                final ExtensionElementProvider<?> provider;
                if (Message.Body.ELEMENT.equals(name) && StreamOpen.SERVER_NAMESPACE.equals(namespace)) {
                    // XEP-0374 § 2.2: Recipients must accept the body in both namespaces.
                    provider = BODY_ELEMENT_PROVIDER;
                } else {
                    provider = ProviderManager.getExtensionProvider(name, namespace);
                }

                if (provider != null) {
                    payload.add(provider.parse(parser));
                } else {
                    // Not logged at a higher level, as the sender chooses the number of those elements. The name is not logged, as
                    // it is part of the encrypted content.
                    LOGGER.log(Level.FINE, "Ignoring an element of the payload, as there is no provider for it");
                    ParserUtils.forwardToEndTagOfDepth(parser, payloadDepth + 1);
                }
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == payloadDepth) {
                return;
            }
        }
    }

    private static String getRequiredAttribute(XmlPullParser parser, String attributeName)
            throws SmackParsingException.RequiredAttributeMissingException {
        String value = parser.getAttributeValue("", attributeName);
        if (StringUtils.isNullOrEmpty(value)) {
            throw new SmackParsingException.RequiredAttributeMissingException(attributeName);
        }
        return value;
    }

    protected static final class OpenPgpContentElementData {
        final Set<Jid> to;
        final Date timestamp;
        final String rpad;
        final List<XmlElement> payload;

        private OpenPgpContentElementData(Set<Jid> to, Date timestamp, String rpad, List<XmlElement> payload) {
            this.to = to;
            this.timestamp = timestamp;
            this.rpad = rpad;
            this.payload = payload;
        }
    }
}
