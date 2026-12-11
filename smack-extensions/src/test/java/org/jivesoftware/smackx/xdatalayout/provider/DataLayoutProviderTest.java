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
package org.jivesoftware.smackx.xdatalayout.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.jivesoftware.smack.SmackConfiguration;
import org.jivesoftware.smack.packet.Element;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.xdata.packet.DataForm;
import org.jivesoftware.smackx.xdata.provider.DataFormProvider;
import org.jivesoftware.smackx.xdatalayout.packet.DataLayout;
import org.jivesoftware.smackx.xdatalayout.packet.DataLayout.DataFormLayoutElement;
import org.jivesoftware.smackx.xdatalayout.packet.DataLayout.Section;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class DataLayoutProviderTest {

    private static final int LOWERED_MAX_ELEMENT_DEPTH = 16;

    /**
     * The depth of the first section element: the data form has the depth 1 and the page element the depth 2.
     */
    private static final int FIRST_SECTION_DEPTH = 3;

    /**
     * Create a data form with a page whose layout consists of sections which are nested within each other.
     *
     * @param nestedSections the number of nested sections.
     * @return the XML of the data form.
     */
    private static String dataFormWithNestedSections(int nestedSections) {
        StringBuilder sb = new StringBuilder();
        sb.append("<x xmlns='jabber:x:data' type='form'>");
        sb.append("<page xmlns='http://jabber.org/protocol/xdata-layout'>");
        for (int i = 0; i < nestedSections; i++) {
            sb.append("<section>");
        }
        for (int i = 0; i < nestedSections; i++) {
            sb.append("</section>");
        }
        sb.append("</page>");
        sb.append("</x>");
        return sb.toString();
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void nestedSectionsExceedingMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) {
        // The innermost section has the depth 42.
        final String dataForm = dataFormWithNestedSections(40);

        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            assertThrows(XmlPullParserException.class, () -> SmackTestUtil.parse(dataForm, DataFormProvider.class, parserKind));
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void nestedSectionsAtMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The innermost section has exactly the depth of the limit.
        final int nestedSections = LOWERED_MAX_ELEMENT_DEPTH - FIRST_SECTION_DEPTH + 1;
        final String dataFormString = dataFormWithNestedSections(nestedSections);

        final DataForm dataForm;
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            dataForm = SmackTestUtil.parse(dataFormString, DataFormProvider.class, parserKind);
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }

        List<Element> extensionElements = dataForm.getExtensionElements();
        assertEquals(1, extensionElements.size());
        DataLayout dataLayout = (DataLayout) extensionElements.get(0);

        int sections = 0;
        List<DataFormLayoutElement> layout = dataLayout.getPageLayout();
        while (!layout.isEmpty()) {
            assertEquals(1, layout.size());
            Section section = (Section) layout.get(0);
            sections++;
            layout = section.getSectionLayout();
        }
        assertEquals(nestedSections, sections);
    }
}
