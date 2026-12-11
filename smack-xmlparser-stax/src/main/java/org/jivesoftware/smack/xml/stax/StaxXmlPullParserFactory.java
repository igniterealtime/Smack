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
     * The prefixes of the names of the properties for the limits of the JDK's StAX implementation, in the order in
     * which they are tried: the current one, followed by the legacy one, which is the only one Java 11 supports.
     */
    private static final String[] JDK_LIMIT_PROPERTY_PREFIXES = {
        "jdk.xml.",
        "http://www.oracle.com/xml/jaxp/properties/",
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
        liftJdkLimit("maxElementDepth");

        // The StAX parser of the JDK also limits the size of the entities: it counts every reference to one of the
        // predefined entities, like &amp; or &apos;, against the limit for the size of a general entity and against
        // the limit for the total size of all entities, accumulated over the whole document. With
        // XMPPTCPConnection, the document is the whole stream. Since Java 24, both limits default to 100000, before
        // the total limit was 50000000. Once the references within a stream exceed a limit, the parser throws, and
        // the connection is closed. This happens sooner or later for every stream, and a remote entity can provoke
        // it with a few stanzas. As DTDs are not supported, no entities can be declared, hence these limits protect
        // against nothing here. Therefore lift them too.
        liftJdkLimit("maxGeneralEntitySizeLimit");
        liftJdkLimit("totalEntitySizeLimit");

        // And the StAX parser of the JDK limits the length of a name, to 1000 by default, which includes the names
        // of elements and attributes and the namespaces, and the number of attributes of an element, to 200 by
        // default since Java 24 and to 10000 before. Once a stanza exceeds one of these limits, the parser throws,
        // and what it delivers afterwards does not match the stream any more. Hence the stanza can not be skipped,
        // and the connection is closed. Those limits bound what is already bound by the size of a stanza, which the
        // server restricts. Therefore lift them too. Unlike for the limits above, zero does not mean that there is
        // no limit for every Java version: older ones, like Java 11, would reject every name.
        liftJdkLimit("maxXMLNameLimit", Integer.MAX_VALUE);
        liftJdkLimit("elementAttributeLimit", Integer.MAX_VALUE);
    }

    /**
     * Lift a limit of the JDK's StAX implementation for the parsers created by this factory, by setting it to zero,
     * which means that there is no limit.
     *
     * @param limit the name of the limit, without the prefix of the property.
     */
    private static void liftJdkLimit(String limit) {
        liftJdkLimit(limit, 0);
    }

    /**
     * Lift a limit of the JDK's StAX implementation for the parsers created by this factory, by setting it to the
     * given value.
     *
     * @param limit the name of the limit, without the prefix of the property.
     * @param value the value which lifts the limit.
     */
    private static void liftJdkLimit(String limit, int value) {
        for (String prefix : JDK_LIMIT_PROPERTY_PREFIXES) {
            String property = prefix + limit;
            if (!xmlInputFactory.isPropertySupported(property)) {
                // Either a Java version which does not know this name of the property, or the factory is not the
                // one of the JDK's StAX implementation.
                continue;
            }
            try {
                xmlInputFactory.setProperty(property, value);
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
