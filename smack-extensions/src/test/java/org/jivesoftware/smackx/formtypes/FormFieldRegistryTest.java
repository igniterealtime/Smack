/*
 *
 * Copyright 2025 Florian Schmaus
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
package org.jivesoftware.smackx.formtypes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smackx.xdata.FormField;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class FormFieldRegistryTest {

    private static final String FORM_TYPE = "urn:example:form-field-registry-test";

    @BeforeEach
    public void clearLearnedFields() {
        FormFieldRegistry.clearLearnedFields();
    }

    private static List<FormField> createFields(String prefix, int count) {
        List<FormField> fields = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            fields.add(FormField.booleanBuilder(prefix + i).build());
        }
        return fields;
    }

    @Test
    public void testLoadedEntries() {
        assertEquals(70, FormFieldRegistry.getLoadedFieldEntires());
    }

    @Test
    public void registeredTypeTakesPrecedenceOverLearnedType() {
        final String formType = FORM_TYPE + ":precedence";
        FormFieldRegistry.register(formType, "registered-first", FormField.Type.text_single);
        FormFieldRegistry.learn(formType, List.of(
                        FormField.booleanBuilder("registered-first").build(),
                        FormField.booleanBuilder("learned-first").build()));
        assertEquals(FormField.Type.text_single, FormFieldRegistry.lookup(formType, "registered-first"));
        assertNull(FormFieldRegistry.lookupLearned(formType, "registered-first"));

        assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(formType, "learned-first"));
        assertNull(FormFieldRegistry.lookupRegistered(formType, "learned-first"));

        // Must not fail because of the different learned type.
        FormFieldRegistry.register(formType, "learned-first", FormField.Type.text_single);
        assertEquals(FormField.Type.text_single, FormFieldRegistry.lookup(formType, "learned-first"));
    }

    @Test
    public void contradictingLearnedTypesAreNotUsed() {
        List<FormField> bool = List.of(FormField.booleanBuilder("choice").build());
        List<FormField> textSingle = List.of(FormField.textSingleBuilder("choice").build());

        FormFieldRegistry.learn(FORM_TYPE, bool);
        FormFieldRegistry.learn(FORM_TYPE, bool);
        assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(FORM_TYPE, "choice"));

        FormFieldRegistry.learn(FORM_TYPE, textSingle);
        assertNull(FormFieldRegistry.lookup(FORM_TYPE, "choice"));

        FormFieldRegistry.learn(FORM_TYPE, textSingle);
        assertNull(FormFieldRegistry.lookup(FORM_TYPE, "choice"));
    }

    @Test
    public void fieldsWithoutFormTypeAreOnlyLearnedInClarkNotation() {
        FormFieldRegistry.learn(null, List.of(
                        FormField.booleanBuilder("plain").build(),
                        FormField.booleanBuilder("{urn:example}clark").build()));
        assertNull(FormFieldRegistry.lookup(null, "plain"));
        assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(null, "{urn:example}clark"));
    }

    @Test
    public void numberOfLearnedFieldsPerFormIsLimited() {
        final int limit = FormFieldRegistry.MAX_LEARNED_FIELDS_PER_FORM;
        FormFieldRegistry.learn(FORM_TYPE, createFields("field", limit + 1));

        assertEquals(limit, FormFieldRegistry.getLearnedFieldsCount());
        assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(FORM_TYPE, "field" + (limit - 1)));
        assertNull(FormFieldRegistry.lookup(FORM_TYPE, "field" + limit));
    }

    @Test
    public void numberOfLearnedFieldsIsLimited() {
        FormFieldRegistry.learn(FORM_TYPE, List.of(
                        FormField.booleanBuilder("used").build(),
                        FormField.booleanBuilder("unused").build()));

        final int fieldsPerForm = FormFieldRegistry.MAX_LEARNED_FIELDS_PER_FORM;
        final int forms = FormFieldRegistry.MAX_LEARNED_FIELDS / fieldsPerForm + 1;
        for (int i = 0; i < forms; i++) {
            FormFieldRegistry.learn(FORM_TYPE + i, createFields("field", fieldsPerForm));
            // The least recently used fields are dropped first.
            assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(FORM_TYPE, "used"));
        }

        assertEquals(FormFieldRegistry.MAX_LEARNED_FIELDS, FormFieldRegistry.getLearnedFieldsCount());
        assertNull(FormFieldRegistry.lookup(FORM_TYPE, "unused"));
    }

    @Test
    public void longNamesAreNotLearned() {
        final String longestName = "x".repeat(FormFieldRegistry.MAX_LEARNED_NAME_LENGTH);
        final String tooLongName = longestName + "x";

        FormFieldRegistry.learn(FORM_TYPE, List.of(FormField.booleanBuilder(tooLongName).build()));
        FormFieldRegistry.learn(tooLongName, List.of(FormField.booleanBuilder("field").build()));
        assertEquals(0, FormFieldRegistry.getLearnedFieldsCount());

        FormFieldRegistry.learn(longestName, List.of(FormField.booleanBuilder(longestName).build()));
        assertEquals(FormField.Type.bool, FormFieldRegistry.lookup(longestName, longestName));
    }
}
