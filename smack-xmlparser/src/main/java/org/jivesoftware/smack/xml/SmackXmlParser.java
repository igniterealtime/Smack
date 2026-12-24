/*
 *
 * Copyright 2019-2021 Florian Schmaus.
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

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.ServiceLoader;

public class SmackXmlParser {

    private static XmlPullParserFactory xmlPullParserFactory;

    /**
     * The factory which was found via the Service Provider Interface (SPI).
     */
    private static XmlPullParserFactory spiXmlPullParserFactory;

    public static XmlPullParserFactory getXmlPullParserFactory() {
        final XmlPullParserFactory xmlPullParserFactory = SmackXmlParser.xmlPullParserFactory;
        if (xmlPullParserFactory != null) {
            return xmlPullParserFactory;
        }

        return getSpiXmlPullParserFactory();
    }

    private static synchronized XmlPullParserFactory getSpiXmlPullParserFactory() {
        if (spiXmlPullParserFactory != null) {
            return spiXmlPullParserFactory;
        }

        // The context class loader depends on the thread which happens to be the first one to use Smack, and may not be
        // able to see Smack at all, for example if this is a thread of ForkJoinPool.commonPool() in an application
        // server. Hence try the class loader of Smack first.
        ClassLoader[] classLoaders = {
            SmackXmlParser.class.getClassLoader(),
            Thread.currentThread().getContextClassLoader(),
        };
        for (ClassLoader classLoader : classLoaders) {
            Iterator<XmlPullParserFactory> iterator = ServiceLoader.load(XmlPullParserFactory.class, classLoader).iterator();
            if (iterator.hasNext()) {
                spiXmlPullParserFactory = iterator.next();
                return spiXmlPullParserFactory;
            }
        }

        throw new IllegalStateException(
                "No XmlPullParserFactory registered with Service Provider Interface (SPI). Is smack-xmlparser-xpp3 or smack-xmlparser-stax in classpath?");
    }

    public static void setXmlPullParserFactory(XmlPullParserFactory xmlPullParserFactory) {
        SmackXmlParser.xmlPullParserFactory = xmlPullParserFactory;
    }

    /**
     * Creates a new XmlPullParser suitable for parsing XMPP. This means in particular that
     * FEATURE_PROCESS_NAMESPACES is enabled.
     * <p>
     * Note that not all XmlPullParser implementations will return a String on
     * <code>getText()</code> if the parser is on START_ELEMENT or END_ELEMENT. So you must not rely on this
     * behavior when using the parser.
     * </p>
     *
     * @param reader a reader to read the XML data from.
     * @return A suitable XmlPullParser for XMPP parsing.
     * @throws XmlPullParserException in case of an XmlPullParserException.
     */
    public static XmlPullParser newXmlParser(Reader reader) throws XmlPullParserException {
        XmlPullParserFactory xmlPullParserFactory = getXmlPullParserFactory();
        return xmlPullParserFactory.newXmlPullParser(reader);
    }

    public static XmlPullParser newXmlParser(InputStream inputStream) throws XmlPullParserException {
        CharsetDecoder utf8Decoder = StandardCharsets.UTF_8.newDecoder();
        InputStreamReader inputStreamReader = new InputStreamReader(inputStream, utf8Decoder);
        Reader reader = new BufferedReader(inputStreamReader);
        return newXmlParser(reader);
    }
}
