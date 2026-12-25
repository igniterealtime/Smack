/*
 *
 * Copyright 2020-2025 Florian Schmaus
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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.xml.namespace.QName;

import org.jivesoftware.smack.util.EqualsUtil;
import org.jivesoftware.smack.util.FileUtils;
import org.jivesoftware.smack.util.HashCode;
import org.jivesoftware.smack.util.Objects;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.util.XmlUtil;
import org.jivesoftware.smack.xml.SmackXmlParser;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.TextSingleFormField;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.jxmpp.util.cache.LruCache;

/**
 * The registry of the types of form fields, which is used to determine the type of fields in received forms that do not
 * specify it. XEP-0004 allows this for forms of type 'submit' and 'result'.
 * <p>
 * There are two kinds of types: <em>registered</em> ones are part of Smack, or were registered by the application,
 * either explicitly or by building a form of type 'form'. <em>Learned</em> ones were found in received forms. As every
 * remote entity is able to send us a form, learned types are only a hint. They never take precedence over registered
 * types, and only a limited number of them is remembered.
 * </p>
 */
public class FormFieldRegistry {

    private static final Logger LOGGER = Logger.getLogger(FormFieldRegistry.class.getName());

    private static final Map<String, Map<String, FormField.Type>> REGISTRY = new HashMap<>();

    private static final Map<String, FormField.Type> CLARK_NOTATION_FIELD_REGISTRY = new ConcurrentHashMap<>();

    private static final Map<String, FormField.Type> LOOKASIDE_FIELD_REGISTRY = new ConcurrentHashMap<>();

    /**
     * The maximum number of fields, of all forms, whose learned type is remembered.
     */
    static final int MAX_LEARNED_FIELDS = 3000;

    /**
     * The maximum number of fields learned from a single form, so that one form can not displace everything else.
     */
    static final int MAX_LEARNED_FIELDS_PER_FORM = 300;

    /**
     * The maximum length of the form type and of the field name of a learned field.
     */
    static final int MAX_LEARNED_NAME_LENGTH = 256;

    /**
     * The learned types. The value is empty if received forms contradicted each other regarding the type of the field.
     * Guarded by itself.
     */
    private static final LruCache<FormTypeAndFieldName, Optional<FormField.Type>> LEARNED_FIELDS = new LruCache<>(
                    MAX_LEARNED_FIELDS);

    static {
        try {
            loadFormFieldRegistryEntries();
        } catch (IOException | IllegalStateException | XmlPullParserException | URISyntaxException e) {
            LOGGER.log(Level.SEVERE, "Failed to load form field registry entries", e);
        }
    }

    private static int loadedFieldEntries;

    static int getLoadedFieldEntires() {
        return loadedFieldEntries;
    }

    private static void loadFormFieldRegistryEntry(InputStream inputStream, String source) throws XmlPullParserException, IOException {
        var parser = SmackXmlParser.newXmlParser(inputStream);
        if (parser.nextTag() != XmlPullParser.TagEvent.START_ELEMENT) throw new IllegalStateException();
        var elementName = parser.getName();
        if (!elementName.equals("form_type"))
            throw new IllegalStateException(
                            source + " does not start with 'form_type' element but with " + elementName);

        String formType = null;
        outerloop: while (true) {
            XmlPullParser.Event eventType = parser.next();
            switch (eventType) {
            case START_ELEMENT:
                var name = parser.getName();
                switch (name) {
                case "name":
                    formType = parser.nextText();
                    if (formType.isEmpty()) throw new IllegalStateException();
                    break;
                case "field":
                    var fieldName = parser.getAttributeValue("var");
                    var typeString = parser.getAttributeValue("type");
                    var type = FormField.Type.fromString(typeString);
                    if (formType == null) throw new IllegalStateException();

                    FormFieldRegistry.register(formType, fieldName, type);
                    loadedFieldEntries++;
                    LOGGER.finer("Registered " + fieldName + " for form " + formType + " with type " + type + " [" + source + "]");
                    break;
                }
                break;
            case END_DOCUMENT:
                break outerloop;
            default:
                // Catch all for incomplete switch (MissingCasesInEnumSwitch) statement.
                break;
            }
        }
    }

    @SuppressWarnings("incomplete-switch")
    private static void parseRegistryPath(XmlPullParser parser) throws IOException, XmlPullParserException {
        var path = parser.getAttributeValue("path");
        if (path == null) throw new IllegalStateException();
        int depth = parser.getDepth();
        outerloop: while (true) {
            var eventType = parser.next();
            switch (eventType) {
            case START_ELEMENT:
                var name = parser.getName();
                switch (name) {
                case "registry-file":
                    var filename = parser.getAttributeValue("name");
                    if (filename == null) throw new IllegalStateException();
                    var filepath = path + "/" + filename;
                    try (var inputStream = FileUtils.getStreamForClasspathFile(filepath)) {
                        loadFormFieldRegistryEntry(inputStream, filepath);
                    } catch (IOException e) {
                        LOGGER.log(Level.SEVERE, "Could not load " + filepath, e);
                    }
                    break;
                default:
                    throw new IllegalStateException("Unexpected element: " + name);
                }
                break;
            case END_ELEMENT:
                if (parser.getDepth() == depth) {
                    break outerloop;
                }
            }
        }
    }

    @SuppressWarnings("incomplete-switch")
    private static void loadFormFieldRegistryEntries() throws IOException, IllegalStateException, XmlPullParserException, URISyntaxException {
        var formRegistryUrl = URI.create("classpath:org.igniterealtime.smack/xdata/form-registry/form-registry.xml");
        try (var inputStream = FileUtils.getStreamForUri(formRegistryUrl, FormFieldRegistry.class.getClassLoader())) {
            var parser = SmackXmlParser.newXmlParser(inputStream);
            if (parser.nextTag() != XmlPullParser.TagEvent.START_ELEMENT) throw new IllegalStateException();
            if (!parser.getQName().equals(new QName("https://igniterealtime.org/projects/smack", "form-registry"))) throw new IllegalStateException();
            outerloop: while (true) {
                var eventType = parser.next();
                switch (eventType) {
                case START_ELEMENT:
                    var name = parser.getName();
                    switch (name) {
                    case "registry-path":
                        parseRegistryPath(parser);
                        break;
                    default:
                        throw new IllegalStateException("Unexpected element: " + name);
                    }
                    break;
                case END_DOCUMENT:
                    break outerloop;
                }
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    public static void register(DataForm dataForm) {
        // TODO: Also allow forms of type 'result'?
        if (dataForm.getType() != DataForm.Type.form) {
            throw new IllegalArgumentException();
        }

        String formType = null;
        TextSingleFormField hiddenFormTypeField = dataForm.getHiddenFormTypeField();
        if (hiddenFormTypeField != null) {
            formType = hiddenFormTypeField.getValue();
        }

        for (FormField formField : dataForm.getFields()) {
            // Note that we can compare here by reference equality to skip the hidden form type field.
            if (formField == hiddenFormTypeField) {
                continue;
            }

            FormField.Type type = formField.getType();
            if (type == FormField.Type.fixed) {
                continue;
            }

            String fieldName = formField.getFieldName();
            register(formType, fieldName, type);
        }
    }

    public static void register(String formType, FormField.Type fieldType, String... fieldNames) {
        for (String fieldName : fieldNames) {
            register(formType, fieldName, fieldType);
        }
    }

    public static void register(String formType, String fieldName, FormField.Type fieldType) {
        StringUtils.requireNotNullNorEmpty(fieldName, "fieldName must be provided");
        Objects.requireNonNull(fieldType);

        if (formType == null) {
            if (XmlUtil.isClarkNotation(fieldName)) {
                CLARK_NOTATION_FIELD_REGISTRY.put(fieldName, fieldType);
            }
            return;
        }

        FormField.Type previousType;
        synchronized (REGISTRY) {
            Map<String, FormField.Type> fieldNameToType = REGISTRY.get(formType);
            if (fieldNameToType == null) {
                fieldNameToType = new HashMap<>();
                REGISTRY.put(formType, fieldNameToType);
            } else {
                previousType = fieldNameToType.get(fieldName);
                if (previousType != null && previousType != fieldType) {
                    String message = "The field '" + fieldName + "' from form type '" + formType
                                    + "' was already registered with field type '" + previousType
                                    + "' while it is now seen with type '" + fieldType
                                    + "'. Form field types have to be unambigiously."
                                    + " XMPP uses a registry for form field tpes, scoped by the form type."
                                    + " You may find the correct value at https://xmpp.org/registrar/formtypes.html";
                    throw new IllegalArgumentException(message);
                }
            }
            previousType = fieldNameToType.put(fieldName, fieldType);
        }
        if (previousType != null && fieldType != previousType) {
            LOGGER.warning("Form field registry inconsitency detected: Registered field '" + fieldName + "' of type " + fieldType + " but previous type was " + previousType);
        }

    }

    /**
     * Learn the types of the given fields of a received form. In contrast to {@link #register(DataForm)}, this never
     * fails, does not affect registered types, and does only remember a limited number of fields.
     *
     * @param formType the type of the received form, or <code>null</code> if it has none.
     * @param formFields the fields of the received form that explicitly specified their type.
     * @since 4.5.1
     */
    public static void learn(String formType, Collection<? extends FormField> formFields) {
        if (formType != null && formType.length() > MAX_LEARNED_NAME_LENGTH) {
            return;
        }

        int learnedFields = 0;
        for (FormField formField : formFields) {
            FormField.Type type = formField.getType();
            String fieldName = formField.getFieldName();
            if (type == FormField.Type.fixed || StringUtils.isNullOrEmpty(fieldName)
                            || fieldName.equals(FormField.FORM_TYPE) || fieldName.length() > MAX_LEARNED_NAME_LENGTH) {
                continue;
            }
            // Without a form type, only field names in clark notation are unambiguous.
            if (formType == null && !XmlUtil.isClarkNotation(fieldName)) {
                continue;
            }
            if (lookupRegistered(formType, fieldName) != null) {
                continue;
            }

            if (++learnedFields > MAX_LEARNED_FIELDS_PER_FORM) {
                LOGGER.fine("Not learning further field types from form of type '" + formType + "', as it has too many fields");
                return;
            }

            FormTypeAndFieldName key = new FormTypeAndFieldName(formType, fieldName);
            synchronized (LEARNED_FIELDS) {
                Optional<FormField.Type> previousType = LEARNED_FIELDS.lookup(key);
                if (previousType == null) {
                    LEARNED_FIELDS.put(key, Optional.of(type));
                } else if (previousType.isPresent() && previousType.get() != type) {
                    // We can not tell which one is right, hence use none of them.
                    LEARNED_FIELDS.put(key, Optional.empty());
                }
            }
        }
    }

    /**
     * Lookup the type of a field. A registered type takes precedence over a learned one.
     *
     * @param formType the type of the form, or <code>null</code> if it has none.
     * @param fieldName the name of the field.
     * @return the type of the field or <code>null</code> if it is unknown.
     */
    public static FormField.Type lookup(String formType, String fieldName) {
        FormField.Type type = lookupRegistered(formType, fieldName);
        if (type != null) {
            return type;
        }
        return lookupLearned(formType, fieldName);
    }

    /**
     * Lookup the learned type of a field. Note that the type may be wrong, as every remote entity can send us a form.
     *
     * @param formType the type of the form, or <code>null</code> if it has none.
     * @param fieldName the name of the field.
     * @return the learned type of the field, or <code>null</code> if there is none or if it is ambiguous.
     * @since 4.5.1
     */
    public static FormField.Type lookupLearned(String formType, String fieldName) {
        final Optional<FormField.Type> type;
        synchronized (LEARNED_FIELDS) {
            type = LEARNED_FIELDS.lookup(new FormTypeAndFieldName(formType, fieldName));
        }
        if (type == null) {
            return null;
        }
        return type.orElse(null);
    }

    /**
     * Lookup the type of a field, without considering learned types.
     *
     * @param formType the type of the form, or <code>null</code> if it has none.
     * @param fieldName the name of the field.
     * @return the registered type of the field or <code>null</code> if there is none.
     * @since 4.5.1
     */
    public static FormField.Type lookupRegistered(String formType, String fieldName) {
        if (formType == null) {
            if (XmlUtil.isClarkNotation(fieldName)) {
                return CLARK_NOTATION_FIELD_REGISTRY.get(fieldName);
            }

            return LOOKASIDE_FIELD_REGISTRY.get(fieldName);
        }

        synchronized (REGISTRY) {
            Map<String, FormField.Type> fieldNameToTypeMap = REGISTRY.get(formType);
            if (fieldNameToTypeMap != null) {
                FormField.Type type = fieldNameToTypeMap.get(fieldName);
                if (type != null) {
                    return type;
                }
            }
        }

        return null;
    }

    public static synchronized FormField.Type lookup(String fieldName) {
        return lookup(null, fieldName);
    }

    public static void addLookasideFieldRegistryEntry(String fieldName, FormField.Type formFieldType) {
        LOOKASIDE_FIELD_REGISTRY.put(fieldName, formFieldType);
    }

    static int getLearnedFieldsCount() {
        return LEARNED_FIELDS.size();
    }

    static void clearLearnedFields() {
        LEARNED_FIELDS.clear();
    }

    private static final class FormTypeAndFieldName {
        private final String formType;
        private final String fieldName;

        private FormTypeAndFieldName(String formType, String fieldName) {
            this.formType = formType;
            this.fieldName = fieldName;
        }

        @Override
        public int hashCode() {
            return HashCode.builder()
                            .append(formType)
                            .append(fieldName)
                            .build();
        }

        @Override
        public boolean equals(Object other) {
            return EqualsUtil.equals(this, other, (e, o) ->
                e.append(formType, o.formType)
                 .append(fieldName, o.fieldName)
            );
        }
    }
}
