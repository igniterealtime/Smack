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
package org.jivesoftware.smackx.workgroup.ext.macros;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.jivesoftware.smack.SmackConfiguration;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class MacrosProviderTest {

    private static final int LOWERED_MAX_ELEMENT_DEPTH = 16;

    /**
     * Create a macros IQ whose model consists of macro groups which are nested within each other. The model is the
     * text of an element and parsed on its own, hence the outermost macro group has the depth 1 and the innermost one
     * the depth {@code nestedMacroGroups}.
     *
     * @param nestedMacroGroups the number of nested macro groups.
     * @return the XML of the IQ.
     */
    private static String macrosWithNestedMacroGroups(int nestedMacroGroups) {
        StringBuilder model = new StringBuilder();
        for (int i = 0; i < nestedMacroGroups; i++) {
            model.append("<macrogroup>");
        }
        for (int i = 0; i < nestedMacroGroups; i++) {
            model.append("</macrogroup>");
        }

        return "<iq type='result' id='macros1' from='workgroup@workgroup.example.org' to='agent@example.org/smack'>"
                        + "<macros xmlns='" + Macros.NAMESPACE + "'>"
                        + "<model>" + StringUtils.escapeForXmlText(model) + "</model>"
                        + "</macros>"
                        + "</iq>";
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void nestedMacroGroupsExceedingMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) {
        final String macros = macrosWithNestedMacroGroups(40);

        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            assertThrows(XmlPullParserException.class, () -> SmackTestUtil.parse(macros, new Macros.InternalProvider(), parserKind));
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void nestedMacroGroupsAtMaxElementDepthTest(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        // The innermost macro group has exactly the depth of the limit.
        final int nestedMacroGroups = LOWERED_MAX_ELEMENT_DEPTH;
        final String macrosString = macrosWithNestedMacroGroups(nestedMacroGroups);

        final Macros macros;
        final int previousMaxElementDepth = SmackConfiguration.getMaxElementDepth();
        SmackConfiguration.setMaxElementDepth(LOWERED_MAX_ELEMENT_DEPTH);
        try {
            macros = SmackTestUtil.parse(macrosString, new Macros.InternalProvider(), parserKind);
        } finally {
            SmackConfiguration.setMaxElementDepth(previousMaxElementDepth);
        }

        // The provider does not create a macro group for the outermost element of the model.
        int macroGroups = 0;
        MacroGroup macroGroup = macros.getRootGroup();
        while (macroGroup != null) {
            macroGroups++;
            List<MacroGroup> children = macroGroup.getMacroGroups();
            assertEquals(children.isEmpty() ? 0 : 1, children.size());
            macroGroup = children.isEmpty() ? null : children.get(0);
        }
        assertEquals(nestedMacroGroups - 1, macroGroups);
    }
}
