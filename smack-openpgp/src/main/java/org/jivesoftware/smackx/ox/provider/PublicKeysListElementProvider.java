/*
 *
 * Copyright 2018 Paul Schaub.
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
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jivesoftware.smack.packet.StandardExtensionElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.parsing.StandardExtensionElementProvider;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;

import org.jxmpp.JxmppContext;

/**
 * {@link ExtensionElementProvider} implementation for the {@link PublicKeysListElement}. Entries of the list that are
 * malformed or unknown do not prevent the use of the other keys, see {@link PublicKeysListElement#getUnknownEntries()}.
 */
public final class PublicKeysListElementProvider extends ExtensionElementProvider<PublicKeysListElement> {

    private static final Logger LOGGER = Logger.getLogger(PublicKeysListElementProvider.class.getName());

    public static final PublicKeysListElementProvider TEST_INSTANCE = new PublicKeysListElementProvider();

    @Override
    public PublicKeysListElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
                    throws XmlPullParserException, IOException, SmackParsingException {

        PublicKeysListElement.Builder builder = PublicKeysListElement.builder();

        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                // Read this first, as the entry may be usable even if one of its child elements is not.
                boolean isMetadata = PublicKeysListElement.PubkeyMetadataElement.ELEMENT.equals(parser.getName())
                                && PublicKeysListElement.NAMESPACE.equals(parser.getNamespace());
                String fingerprint = parser.getAttributeValue("", PublicKeysListElement.PubkeyMetadataElement.ATTR_V4_FINGERPRINT);
                String date = parser.getAttributeValue("", PublicKeysListElement.PubkeyMetadataElement.ATTR_DATE);
                StandardExtensionElement entry = parseEntryOrNull(parser, xmlEnvironment, jxmppContext);

                PublicKeysListElement.PubkeyMetadataElement metadata = isMetadata ? toMetadataOrNull(fingerprint, date, entry) : null;
                if (metadata != null) {
                    builder.addMetadata(metadata);
                } else if (entry != null) {
                    builder.addUnknownEntry(entry);
                }
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == initialDepth) {
                return builder.build();
            }
        }
    }

    private static StandardExtensionElement parseEntryOrNull(XmlPullParser parser, XmlEnvironment xmlEnvironment,
                    JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
        final int entryDepth = parser.getDepth();
        try {
            return StandardExtensionElementProvider.INSTANCE.parse(parser, xmlEnvironment, jxmppContext);
        } catch (IllegalArgumentException e) {
            // A StandardExtensionElement can not represent an element without a namespace.
            LOGGER.log(Level.FINE, "Can not keep an entry of the public key list", e);
            ParserUtils.forwardToEndTagOfDepth(parser, entryDepth);
            return null;
        }
    }

    private static PublicKeysListElement.PubkeyMetadataElement toMetadataOrNull(String fingerprint, String dateString,
                    StandardExtensionElement entry) {
        Date date = parseDateOrNull(dateString);
        if (date == null || StringUtils.isNullOrEmpty(fingerprint)) {
            LOGGER.log(Level.FINE, "Unknown entry of the public key list with the fingerprint '" + fingerprint
                            + "' and the date '" + dateString + "'");
            return null;
        }

        try {
            return new PublicKeysListElement.PubkeyMetadataElement(OpenPgpV4Fingerprint.from(fingerprint), date, entry);
        } catch (IllegalArgumentException e) {
            LOGGER.log(Level.FINE, "Unknown entry of the public key list with an invalid fingerprint", e);
            return null;
        }
    }

    static Date parseDateOrNull(String dateString) {
        if (StringUtils.isNullOrEmpty(dateString)) {
            return null;
        }

        try {
            return ParserUtils.getDateFromXep82String(dateString);
        } catch (ParseException | RuntimeException e) {
            // jXMPP also throws unchecked exceptions, depending on the string.
            LOGGER.log(Level.FINE, "Ignoring invalid date", e);
            return null;
        }
    }
}
