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
package org.jivesoftware.smackx.iot.data.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.logging.Level;

import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestUtil;

import org.jivesoftware.smackx.iot.data.element.IoTDataField;
import org.jivesoftware.smackx.iot.data.element.IoTFieldsExtension;
import org.jivesoftware.smackx.iot.data.element.NodeElement;
import org.jivesoftware.smackx.iot.data.element.TimestampElement;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class IoTFieldsExtensionProviderTest {

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyFieldsOfUnknownTypeTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("<fields xmlns='urn:xmpp:iot:sensordata' seqnr='1' done='true'>");
        sb.append("<node nodeId='Device01'>");
        sb.append("<timestamp value='2013-03-07T16:24:30Z'>");
        for (int i = 0; i < 1000; i++) {
            sb.append("<numeric name='Temperature' value='23.4' unit='C'/>");
        }
        sb.append("<int name='Load Level' value='42'/>");
        sb.append("</timestamp>");
        sb.append("</node>");
        sb.append("</fields>");

        IoTFieldsExtension fields;
        int logRecordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(IoTFieldsExtensionProvider.class, Level.INFO)) {
            fields = SmackTestUtil.parse(sb, IoTFieldsExtensionProvider.class, parserKind);
            logRecordCount = counter.getCount();
        }

        // The sender chooses the number of fields, hence it must not determine the number of log records.
        assertEquals(0, logRecordCount);

        assertEquals(1, fields.getSequenceNr());
        assertTrue(fields.isDone());

        List<NodeElement> nodes = fields.getNodes();
        assertEquals(1, nodes.size());
        List<TimestampElement> timestampElements = nodes.get(0).getTimestampElements();
        assertEquals(1, timestampElements.size());
        List<? extends IoTDataField> dataFields = timestampElements.get(0).getDataFields();
        assertEquals(1, dataFields.size());
        IoTDataField.IntField intField = (IoTDataField.IntField) dataFields.get(0);
        assertEquals("Load Level", intField.getName());
        assertEquals(42, intField.getValue());
    }
}
