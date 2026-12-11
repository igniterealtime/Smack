/*
 *
 * Copyright 2020-2020 Florian Schmaus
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
package org.jivesoftware.smack.xml.stax;

import java.io.Reader;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.jivesoftware.smack.xml.XmlPullParserException;
import org.jivesoftware.smack.xml.XmlPullParserFactory;

public class StaxXmlPullParserFactory implements XmlPullParserFactory {

    private static final Logger LOGGER = Logger.getLogger(StaxXmlPullParserFactory.class.getName());

    /**
     * The names of the property of the JDK's StAX implementation which limits the depth of the elements, in the order
     * in which they are tried: the current name, followed by the legacy name, which is the only one Java 11 supports.
     */
    private static final String[] JDK_MAX_ELEMENT_DEPTH_PROPERTIES = {
        "jdk.xml.maxElementDepth",
        "http://www.oracle.com/xml/jaxp/properties/maxElementDepth",
    };

    private static final XMLInputFactory xmlInputFactory = XMLInputFactory.newInstance();

    static {
        // XPP3 appears to coalescing hence we need to configure our StAX parser to also return all available text on
        // getText().
        xmlInputFactory.setProperty(XMLInputFactory.IS_COALESCING, true);
        // Internal and external entity references are prohibited in XMPP (RFC 6120 § 11.1).
        xmlInputFactory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        xmlInputFactory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        // We don't need to support DTDs in XMPP.
        xmlInputFactory.setProperty(XMLInputFactory.SUPPORT_DTD, false);

        // Since Java 24, the StAX parser of the JDK limits the depth of the elements to 100 by default. Once an
        // element exceeds this limit, the parser throws, and it throws again every time it is asked for the next
        // event. Hence Smack could not skip the stanza which contains the element, but would have to close the
        // connection. And it would have to do so again after every reconnect if the stanza is redelivered, for
        // example from the offline storage or the history of a chat room. Smack applies an own limit where it
        // descends recursively into nested elements, see SmackConfiguration.getMaxElementDepth(), and everything
        // else it does with deeply nested elements is iterative. Therefore lift the limit of the JDK for the parsers
        // created by this factory, where zero means that there is no limit. Note that a value set via the API of the
        // factory takes precedence over the jdk.xml.maxElementDepth system property.
        for (String property : JDK_MAX_ELEMENT_DEPTH_PROPERTIES) {
            if (!xmlInputFactory.isPropertySupported(property)) {
                // Either a Java version which does not know this name of the property, or the factory is not the
                // one of the JDK's StAX implementation.
                continue;
            }
            try {
                xmlInputFactory.setProperty(property, 0);
                break;
            } catch (IllegalArgumentException e) {
                LOGGER.log(Level.FINE, "Could not set the StAX property " + property, e);
            }
        }
    }

    @Override
    public StaxXmlPullParser newXmlPullParser(Reader reader) throws XmlPullParserException {
        XMLStreamReader xmlStreamReader;
        try {
            xmlStreamReader = xmlInputFactory.createXMLStreamReader(reader);
        } catch (XMLStreamException e) {
            throw new XmlPullParserException(e);
        }
        return new StaxXmlPullParser(xmlStreamReader);
    }
}
