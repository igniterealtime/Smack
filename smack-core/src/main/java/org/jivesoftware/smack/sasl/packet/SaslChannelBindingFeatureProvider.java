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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.JxmppContext;

public final class SaslChannelBindingFeatureProvider extends ExtensionElementProvider<SaslChannelBindingFeature> {

    public static final SaslChannelBindingFeatureProvider INSTANCE = new SaslChannelBindingFeatureProvider();

    private SaslChannelBindingFeatureProvider() {
    }

    @Override
    public SaslChannelBindingFeature parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                    JxmppContext jxmppContext) throws XmlPullParserException, IOException {
        List<String> channelBindingTypes = new ArrayList<>();
        while (true) {
            XmlPullParser.Event event = parser.next();
            if (event == XmlPullParser.Event.START_ELEMENT) {
                if (parser.getDepth() == initialDepth + 1
                                && SaslChannelBindingFeature.CHANNEL_BINDING_ELEMENT.equals(parser.getName())
                                && SaslChannelBindingFeature.NAMESPACE.equals(parser.getNamespace())) {
                    String channelBindingType = parser.getAttributeValue("type");
                    if (StringUtils.isNotEmpty(channelBindingType)) {
                        channelBindingTypes.add(channelBindingType);
                    }
                }
            } else if (event == XmlPullParser.Event.END_ELEMENT && parser.getDepth() == initialDepth) {
                return new SaslChannelBindingFeature(channelBindingTypes);
            }
        }
    }
}
