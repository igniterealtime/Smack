/*
 *
 * Copyright 2026 Florian Schmaus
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
package org.jivesoftware.smackx.si.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.util.logging.Level;

import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.si.packet.StreamInitiation;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class StreamInitiationProviderTest {

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyFileElementsWithInvalidSizeTest(SmackTestUtil.XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        StringBuilder xml = new StringBuilder();
        xml.append("<iq from='juliet@capulet.lit/balcony'"
                        +      " id='offer1'"
                        +      " to='romeo@montague.lit/orchard'"
                        +      " type='set'>"
                        +    "<si xmlns='http://jabber.org/protocol/si'"
                        +        " id='a0'"
                        +        " mime-type='text/plain'"
                        +        " profile='http://jabber.org/protocol/si/profile/file-transfer'>");
        for (int i = 0; i < 1000; i++) {
            xml.append("<file xmlns='http://jabber.org/protocol/si/profile/file-transfer' name='test.txt' size='x'/>");
        }
        xml.append("</si></iq>");

        StreamInitiation streamInitiation;
        int logRecordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(StreamInitiationProvider.class, Level.INFO)) {
            streamInitiation = SmackTestUtil.parse(xml, StreamInitiationProvider.class, parserKind);
            logRecordCount = counter.getCount();
        }

        // The sender chooses the number of file elements, hence it must not determine the number of log records.
        assertEquals(0, logRecordCount);

        assertEquals("a0", streamInitiation.getSessionID());
        StreamInitiation.File file = streamInitiation.getFile();
        assertNotNull(file);
        assertEquals("test.txt", file.getName());
        assertEquals(0, file.getSize());
    }
}
