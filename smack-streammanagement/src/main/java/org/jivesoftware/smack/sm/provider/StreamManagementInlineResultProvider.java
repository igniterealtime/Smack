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
package org.jivesoftware.smack.sm.provider;

import java.io.IOException;

import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.provider.ExtensionElementProvider;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.JxmppContext;

/**
 * The providers for the results of Stream Management (XEP-0198) requests which were issued inline with SASL2
 * (XEP-0388) and Bind 2 (XEP-0386). In this case, the results are not received as nonzas, but as child elements of
 * the SASL2 success element and of the Bind 2 bound element.
 */
public final class StreamManagementInlineResultProvider {

    private StreamManagementInlineResultProvider() {
    }

    public static final class EnabledProvider extends ExtensionElementProvider<Enabled> {

        public static final EnabledProvider INSTANCE = new EnabledProvider();

        private EnabledProvider() {
        }

        @Override
        public Enabled parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException {
            return ParseStreamManagement.enabled(parser);
        }
    }

    public static final class FailedProvider extends ExtensionElementProvider<Failed> {

        public static final FailedProvider INSTANCE = new FailedProvider();

        private FailedProvider() {
        }

        @Override
        public Failed parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException {
            return ParseStreamManagement.failed(parser);
        }
    }

    public static final class ResumedProvider extends ExtensionElementProvider<Resumed> {

        public static final ResumedProvider INSTANCE = new ResumedProvider();

        private ResumedProvider() {
        }

        @Override
        public Resumed parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
            return ParseStreamManagement.resumed(parser);
        }
    }
}
