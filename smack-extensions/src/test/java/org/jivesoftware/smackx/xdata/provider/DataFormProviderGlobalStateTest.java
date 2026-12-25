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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.SmackTestUtil.XmlPullParserKind;

import org.jivesoftware.smackx.formtypes.FormFieldRegistry;
import org.jivesoftware.smackx.pubsub.form.FilledConfigureForm;
import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.form.FillableForm;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests how received forms affect the way other forms are parsed.
 */
public class DataFormProviderGlobalStateTest {

    private static DataForm parse(String xml, XmlPullParserKind parserKind) throws Exception {
        return SmackTestUtil.parse(xml, DataFormProvider.class, parserKind);
    }

    private static DataForm parse(String type, String formType, String fields, XmlPullParserKind parserKind) throws Exception {
        return parse("<x xmlns='jabber:x:data' type='" + type + "'>"
                        + "<field var='FORM_TYPE' type='hidden'><value>" + formType + "</value></field>"
                        + fields + "</x>", parserKind);
    }

    /**
     * Forms received from different entities may contradict each other. This must not cause the parsing of any of them to
     * fail, and explicitly specified types must be honored.
     *
     * @param parserKind the parser to use.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void receivedFormsMayContradictEachOther(XmlPullParserKind parserKind) throws Exception {
        final String formType = "urn:example:contradiction:" + parserKind;

        DataForm first = parse("form", formType, "<field var='choice' type='boolean'/>", parserKind);
        // Neither must a modified copy of the received form register the type.
        first.asBuilder().build();
        assertNull(FormFieldRegistry.lookupRegistered(formType, "choice"));

        DataForm second = parse("form", formType, "<field var='choice' type='list-single'/>", parserKind);
        assertEquals(FormField.Type.list_single, second.getField("choice").getType());

        DataForm submitted = parse("submit", formType, "<field var='choice'><value>1</value></field>", parserKind);
        assertEquals(FormField.Type.text_single, submitted.getField("choice").getType());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void typesAreLearnedFromReceivedForm(XmlPullParserKind parserKind) throws Exception {
        final String formType = "urn:example:learn:" + parserKind;
        DataForm received = parse("form", formType, "<field var='flag' type='boolean'/><field var='who' type='jid-multi'/>",
                        parserKind);

        FillableForm fillableForm = new FillableForm(received);
        fillableForm.setAnswer("flag", true);
        fillableForm.setAnswer("who", List.of("alice@example.org"));
        String xml = fillableForm.getDataFormToSubmit().toXML().toString();
        assertFalse(xml.contains("boolean"), xml);

        DataForm submitted = parse(xml, parserKind);
        assertEquals(FormField.Type.bool, submitted.getField("flag").getType());
        assertEquals(FormField.Type.jid_multi, submitted.getField("who").getType());
    }

    /**
     * The learned type may be wrong, as it originates from another received form. Hence it must not be used if the values
     * do not fit, and especially must not cause the parsing to fail.
     *
     * @param parserKind the parser to use.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void unsuitableLearnedTypesAreNotUsed(XmlPullParserKind parserKind) throws Exception {
        final String formType = "urn:example:unsuitable:" + parserKind;
        parse("form", formType, "<field var='flag' type='boolean'/><field var='flags' type='boolean'/>"
                        + "<field var='jid' type='jid-single'/><field var='jids' type='jid-multi'/>", parserKind);

        DataForm submitted = parse("submit", formType, "<field var='flag'><value>hello</value></field>"
                        + "<field var='flags'><value>1</value><value>0</value></field>"
                        + "<field var='jid'><value>@</value></field>"
                        + "<field var='jids'><value>alice@example.org</value><value>@</value></field>", parserKind);
        assertEquals(FormField.Type.text_single, submitted.getField("flag").getType());
        assertEquals("hello", submitted.getField("flag").getFirstValue());
        assertEquals(FormField.Type.text_multi, submitted.getField("flags").getType());
        assertEquals(FormField.Type.text_single, submitted.getField("jid").getType());
        assertEquals(FormField.Type.text_multi, submitted.getField("jids").getType());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void onlyExplicitTypesAreLearned(XmlPullParserKind parserKind) throws Exception {
        final String formType = "urn:example:explicit:" + parserKind;
        parse("form", formType, "<field var='untyped'/><field var='unknown' type='example'/>"
                        + "<field var='typed' type='text-single'/>", parserKind);
        assertNull(FormFieldRegistry.lookup(formType, "untyped"));
        assertNull(FormFieldRegistry.lookup(formType, "unknown"));
        assertEquals(FormField.Type.text_single, FormFieldRegistry.lookup(formType, "typed"));
    }

    /**
     * XEP-0060 § 8.2.5, Example 151: the fields in a notification about a changed node configuration have no type.
     *
     * @param parserKind the parser to use.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void untypedNodeConfiguration(XmlPullParserKind parserKind) throws Exception {
        // A form with wrong types must not have an effect.
        parse("form", FilledConfigureForm.FORM_TYPE, "<field var='pubsub#deliver_payloads' type='text-single'/>", parserKind);

        DataForm result = parse("result", FilledConfigureForm.FORM_TYPE,
                        "<field var='pubsub#title'><value>Princely Musings (Atom)</value></field>"
                        + "<field var='pubsub#deliver_payloads'><value>1</value></field>"
                        + "<field var='pubsub#notify_config'><value>0</value></field>"
                        + "<field var='pubsub#max_items'><value>10</value></field>", parserKind);
        FilledConfigureForm configuration = new FilledConfigureForm(result);
        assertEquals("Princely Musings (Atom)", configuration.readFirstValue("pubsub#title"));
        assertTrue(configuration.isDeliverPayloads());
        assertFalse(configuration.isNotifyConfig());
        assertEquals(10, configuration.getMaxItems());
    }

    @Test
    public void localFormDeterminesFieldTypes() throws Exception {
        final String formType = "urn:example:local-form";
        DataForm.builder(DataForm.Type.form)
                        .setFormType(formType)
                        .addField(FormField.jidSingleBuilder("who").build())
                        .build();
        assertEquals(FormField.Type.jid_single, FormFieldRegistry.lookupRegistered(formType, "who"));

        DataForm submitted = parse("submit", formType, "<field var='who'><value>alice@example.org</value></field>",
                        XmlPullParserKind.StAX);
        assertEquals(FormField.Type.jid_single, submitted.getField("who").getType());
    }
}
