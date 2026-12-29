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
package org.jivesoftware.smack.util;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;

import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.api.Test;

public class ParserUtilsTest {

    /**
     * Some parsers return END_DOCUMENT for every call of next() once the end was reached.
     *
     * @throws XmlPullParserException never.
     * @throws IOException never.
     */
    @Test
    public void forwardToEndTagOfDepthThrowsAtEndOfDocumentTest() throws XmlPullParserException, IOException {
        XmlPullParser parser = mock(XmlPullParser.class);
        when(parser.getEventType()).thenReturn(XmlPullParser.Event.START_ELEMENT);
        when(parser.next()).thenReturn(XmlPullParser.Event.END_DOCUMENT);

        assertThrows(XmlPullParserException.class, () -> ParserUtils.forwardToEndTagOfDepth(parser, 1));
    }
}
