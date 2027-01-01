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

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.ParserUtils;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.ox.OpenPgpV4Fingerprint;
import org.jivesoftware.smackx.ox.element.PublicKeysListElement;

import org.jxmpp.JxmppContext;

/**
 * {@link ExtensionElementProvider} implementation for the {@link PublicKeysListElement}. Malformed entries of the list
 * are ignored, as they should not prevent the use of the other keys.
 */
public final class PublicKeysListElementProvider extends ExtensionElementProvider<PublicKeysListElement> {

    private static final Logger LOGGER = Logger.getLogger(PublicKeysListElementProvider.class.getName());

    public static final PublicKeysListElementProvider TEST_INSTANCE = new PublicKeysListElementProvider();

    @Override
    public PublicKeysListElement parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment, JxmppContext jxmppContext)
                    throws XmlPullParserException, IOException, ParseException {

        PublicKeysListElement.Builder builder = PublicKeysListElement.builder();

        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                int childDepth = parser.getDepth();
                if (PublicKeysListElement.PubkeyMetadataElement.ELEMENT.equals(parser.getName())
                                && PublicKeysListElement.NAMESPACE.equals(parser.getNamespace())) {
                    PublicKeysListElement.PubkeyMetadataElement metadata = parseMetadata(parser);
                    if (metadata != null) {
                        builder.addMetadata(metadata);
                    }
                }
                ParserUtils.forwardToEndTagOfDepth(parser, childDepth);
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == initialDepth) {
                return builder.build();
            }
        }
    }

    private static PublicKeysListElement.PubkeyMetadataElement parseMetadata(XmlPullParser parser) {
        String fingerprintString = parser.getAttributeValue(null,
                        PublicKeysListElement.PubkeyMetadataElement.ATTR_V4_FINGERPRINT);
        String dateString = parser.getAttributeValue(null, PublicKeysListElement.PubkeyMetadataElement.ATTR_DATE);

        Date date = parseDateOrNull(dateString);
        if (date == null || StringUtils.isNullOrEmpty(fingerprintString)) {
            LOGGER.log(Level.FINE, "Ignoring entry of the public key list with the fingerprint '" + fingerprintString
                            + "' and the date '" + dateString + "'");
            return null;
        }

        final OpenPgpV4Fingerprint fingerprint;
        try {
            fingerprint = OpenPgpV4Fingerprint.from(fingerprintString);
        } catch (IllegalArgumentException e) {
            LOGGER.log(Level.FINE, "Ignoring entry of the public key list with an invalid fingerprint", e);
            return null;
        }

        return new PublicKeysListElement.PubkeyMetadataElement(fingerprint, date);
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
