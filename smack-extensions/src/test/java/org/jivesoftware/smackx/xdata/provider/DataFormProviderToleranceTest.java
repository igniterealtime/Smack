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

import java.util.Arrays;
import java.util.Collections;

import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.SmackTestUtil.XmlPullParserKind;

import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.ListMultiFormField;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests that {@link DataFormProvider} tolerates what it does not know.
 */
public class DataFormProviderToleranceTest {

    private static final String UNKNOWN = "<unknown xmlns='urn:example:unknown'>text"
                    + "<field xmlns='jabber:x:data' var='nested'><value>nested</value></field>"
                    + "<value xmlns='jabber:x:data'>nested</value>"
                    + "</unknown>";

    private static DataForm parse(String type, String content, XmlPullParserKind parserKind) throws Exception {
        return SmackTestUtil.parse(
                        "<x xmlns='jabber:x:data' type='" + type + "'>" + content + "</x>", DataFormProvider.class,
                        parserKind);
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void unknownElementsAreSkipped(XmlPullParserKind parserKind) throws Exception {
        DataForm form = parse("form", UNKNOWN
                        + "<field var='foo' type='list-multi'>" + UNKNOWN + "<value>bar</value>"
                        + "<option>" + UNKNOWN + "<value>bar</value>" + UNKNOWN + "</option></field>", parserKind);
        assertEquals(1, form.getFields().size());
        FormField field = form.getField("foo");
        assertEquals(Collections.singletonList("bar"), field.getValuesAsString());
        assertEquals("bar", field.ifPossibleAs(ListMultiFormField.class).getOptions().get(0).getValue().getValue());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void unknownElementsInItemAndReportedAreSkipped(XmlPullParserKind parserKind) throws Exception {
        DataForm form = parse("result", "<reported>" + UNKNOWN + "<field var='foo' type='text-single'/></reported>"
                        + "<item>" + UNKNOWN + "<field var='foo'><value>bar</value></field></item>", parserKind);
        assertEquals(1, form.getReportedData().getFields().size());
        assertEquals(1, form.getItems().get(0).getFields().size());
        assertEquals("bar", form.getItems().get(0).getFields().get(0).getFirstValue());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void fieldOfUnknownTypeIsTextSingle(XmlPullParserKind parserKind) throws Exception {
        DataForm form = parse("form", "<field var='foo' type='example-new-type'><value>a</value>"
                        + "<option><value>a</value></option></field>", parserKind);
        assertEquals(FormField.Type.text_single, form.getField("foo").getType());
        assertEquals("a", form.getField("foo").getFirstValue());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void untypedFieldWithMultipleValuesIsTextMulti(XmlPullParserKind parserKind) throws Exception {
        DataForm form = parse("submit", "<field var='foo'><value>a</value><value>b</value></field>", parserKind);
        assertEquals(FormField.Type.text_multi, form.getField("foo").getType());
        assertEquals(Arrays.asList("a", "b"), form.getField("foo").getValuesAsString());
    }
}
