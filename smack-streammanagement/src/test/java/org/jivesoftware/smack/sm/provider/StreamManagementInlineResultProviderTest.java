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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException.RequiredAttributeMissingException;
import org.jivesoftware.smack.sm.StreamManagementModuleDescriptor;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParser;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;

/**
 * The providers for the results of inline stream management requests are registered as extension element providers.
 * Hence they do not only parse the child elements of the SASL2 success and the Bind 2 bound element, which are sent by
 * the server, but also the child elements of stanzas, which are sent by arbitrary entities.
 */
public class StreamManagementInlineResultProviderTest extends SmackTestSuite {

    @BeforeAll
    public static void initializeModuleDescriptor() throws ClassNotFoundException {
        // The providers are registered when the module descriptor class is initialized.
        Class.forName(StreamManagementModuleDescriptor.class.getName(), true,
                        StreamManagementModuleDescriptor.class.getClassLoader());
    }

    private static Stanza parseStanza(String xml, SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        XmlPullParser parser = SmackTestUtil.getParserFor(xml, parserKind);
        return PacketParserUtils.parseStanza(parser, XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void stanzaWithEnabledElementWithContent(SmackTestUtil.XmlPullParserKind parserKind) throws Exception {
        String xml = "<message xmlns='jabber:client' from='romeo@example.org/orchard' id='message-id'>"
                        + "<enabled xmlns='urn:xmpp:sm:3' id='some-id'><x/>text</enabled>"
                        + "<body>b</body>"
                        + "</message>";

        Message message = assertInstanceOf(Message.class, parseStanza(xml, parserKind));

        assertEquals("b", message.getBody());
        Enabled enabled = assertInstanceOf(Enabled.class, message.getExtension(Enabled.QNAME));
        assertEquals("some-id", enabled.getId());
    }

    @ParameterizedTest
    @EnumSource(SmackTestUtil.XmlPullParserKind.class)
    public void stanzaWithResumedElementWithoutHandledCount(SmackTestUtil.XmlPullParserKind parserKind) {
        String xml = "<message xmlns='jabber:client' from='romeo@example.org/orchard' id='message-id'>"
                        + "<resumed xmlns='urn:xmpp:sm:3'/>"
                        + "<body>b</body>"
                        + "</message>";

        // And not a NullPointerException, which is considered to be a bug of the provider.
        assertThrows(RequiredAttributeMissingException.class, () -> parseStanza(xml, parserKind));
    }
}
