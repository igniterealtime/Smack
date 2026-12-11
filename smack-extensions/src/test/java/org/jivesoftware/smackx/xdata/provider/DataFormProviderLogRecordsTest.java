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
package org.jivesoftware.smackx.xdata.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.logging.Level;

import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestUtil;

import org.jivesoftware.smackx.mediaelement.element.MediaElement;
import org.jivesoftware.smackx.mediaelement.provider.MediaElementProvider;
import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests that the number of log records which are published while a data form is parsed does not depend on the number
 * of child elements the sender put into a form field.
 */
public class DataFormProviderLogRecordsTest {

    private static final int CHILD_ELEMENT_COUNT = 1000;

    /**
     * Create a data form with a single field. The field has a type, as otherwise the type of the field would be
     * looked up, which logs if the field is not registered.
     *
     * @param childElement the child element of the field, which is repeated {@link #CHILD_ELEMENT_COUNT} times.
     * @return the XML of the data form.
     */
    private static String dataFormWithFieldChildElements(String childElement) {
        StringBuilder sb = new StringBuilder();
        sb.append("<x xmlns='jabber:x:data' type='submit'>");
        sb.append("<field var='foo' type='text-single'>");
        for (int i = 0; i < CHILD_ELEMENT_COUNT; i++) {
            sb.append(childElement);
        }
        sb.append("<value>bar</value>");
        sb.append("</field>");
        sb.append("</x>");
        return sb.toString();
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyUnknownFormFieldChildElementsTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        String form = dataFormWithFieldChildElements("<unknown xmlns='urn:example:unknown-form-field-child'/>");

        DataForm dataForm;
        int logRecordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(DataFormProvider.class, Level.INFO)) {
            dataForm = SmackTestUtil.parse(form, DataFormProvider.class, parserKind);
            logRecordCount = counter.getCount();
        }

        assertEquals(0, logRecordCount);

        FormField field = dataForm.getField("foo");
        assertEquals(FormField.Type.text_single, field.getType());
        assertEquals("bar", field.getFirstValue());
        assertTrue(field.getFormFieldChildElements().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void manyMediaElementsWithHeightOnlyTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        FormFieldChildElementProviderManager.addFormFieldChildElementProvider(new MediaElementProvider());

        String form = dataFormWithFieldChildElements("<media xmlns='urn:xmpp:media-element' height='80'/>");

        DataForm dataForm;
        int logRecordCount;
        try (LogRecordCounter counter = LogRecordCounter.attachTo(MediaElementProvider.class, Level.INFO)) {
            dataForm = SmackTestUtil.parse(form, DataFormProvider.class, parserKind);
            logRecordCount = counter.getCount();
        }

        assertEquals(0, logRecordCount);

        FormField field = dataForm.getField("foo");
        assertEquals("bar", field.getFirstValue());
        assertEquals(CHILD_ELEMENT_COUNT, field.getFormFieldChildElements(MediaElement.QNAME).size());
    }
}
