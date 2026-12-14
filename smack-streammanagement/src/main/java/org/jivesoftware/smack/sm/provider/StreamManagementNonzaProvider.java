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
import org.jivesoftware.smack.provider.NonzaProvider;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckAnswer;
import org.jivesoftware.smack.sm.packet.StreamManagement.AckRequest;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.xml.XmlPullParser;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jxmpp.JxmppContext;

/**
 * The providers for the Stream Management (XEP-0198) nonzas a client receives.
 */
public final class StreamManagementNonzaProvider {

    private StreamManagementNonzaProvider() {
    }

    public static final class EnabledProvider extends NonzaProvider<Enabled> {

        public static final EnabledProvider INSTANCE = new EnabledProvider();

        private EnabledProvider() {
        }

        @Override
        public Enabled parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException {
            return ParseStreamManagement.enabled(parser);
        }
    }

    public static final class FailedProvider extends NonzaProvider<Failed> {

        public static final FailedProvider INSTANCE = new FailedProvider();

        private FailedProvider() {
        }

        @Override
        public Failed parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException {
            return ParseStreamManagement.failed(parser);
        }
    }

    public static final class ResumedProvider extends NonzaProvider<Resumed> {

        public static final ResumedProvider INSTANCE = new ResumedProvider();

        private ResumedProvider() {
        }

        @Override
        public Resumed parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
            return ParseStreamManagement.resumed(parser);
        }
    }

    public static final class AckAnswerProvider extends NonzaProvider<AckAnswer> {

        public static final AckAnswerProvider INSTANCE = new AckAnswerProvider();

        private AckAnswerProvider() {
        }

        @Override
        public AckAnswer parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException, SmackParsingException {
            return ParseStreamManagement.ackAnswer(parser);
        }
    }

    public static final class AckRequestProvider extends NonzaProvider<AckRequest> {

        public static final AckRequestProvider INSTANCE = new AckRequestProvider();

        private AckRequestProvider() {
        }

        @Override
        public AckRequest parse(XmlPullParser parser, int initialDepth, XmlEnvironment xmlEnvironment,
                        JxmppContext jxmppContext) throws XmlPullParserException, IOException {
            return ParseStreamManagement.ackRequest(parser);
        }
    }
}
