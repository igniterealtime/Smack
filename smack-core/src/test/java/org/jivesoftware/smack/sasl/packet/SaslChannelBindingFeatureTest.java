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
package org.jivesoftware.smack.sasl.packet;

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class SaslChannelBindingFeatureTest extends SmackTestSuite {

    // XEP-0440 § 2
    private static final String XML = "<sasl-channel-binding xmlns='urn:xmpp:sasl-cb:0'>"
                    + "<channel-binding type='tls-server-end-point'/>"
                    + "<channel-binding type='tls-exporter'/>"
                    + "</sasl-channel-binding>";

    @Test
    public void isRegistered() {
        assertSame(SaslChannelBindingFeatureProvider.INSTANCE,
                        ProviderManager.getStreamFeatureProvider(SaslChannelBindingFeature.ELEMENT, SaslChannelBindingFeature.NAMESPACE));
    }

    @Test
    public void serialize() {
        SaslChannelBindingFeature feature = new SaslChannelBindingFeature(
                        Arrays.asList("tls-server-end-point", "tls-exporter"));
        assertXmlSimilar(XML, feature.toXML(XmlEnvironment.EMPTY).toString());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void parse(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        assertEquals(Arrays.asList("tls-server-end-point", "tls-exporter"), parse(XML, parserKind));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void parseIgnoresUnknownElementsAndMissingTypes(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        String xml = "<sasl-channel-binding xmlns='urn:xmpp:sasl-cb:0'>"
                        + "<channel-binding/>"
                        + "<channel-binding type=''/>"
                        + "<channel-binding xmlns='urn:example' type='wrong-namespace'/>"
                        + "<foo><channel-binding type='nested'/></foo>"
                        + "<channel-binding type='unknown-type'><bar/></channel-binding>"
                        + "</sasl-channel-binding>";
        assertEquals(Arrays.asList("unknown-type"), parse(xml, parserKind));
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void parseWithoutTypes(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        assertEquals(new ArrayList<>(), parse("<sasl-channel-binding xmlns='urn:xmpp:sasl-cb:0'/>", parserKind));
    }

    private static List<String> parse(String xml, SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        SaslChannelBindingFeature feature = SaslChannelBindingFeatureProvider.INSTANCE.parse(parser,
                        parser.getDepth(), XmlEnvironment.EMPTY, null);
        return new ArrayList<>(feature.getChannelBindingTypes());
    }
}
