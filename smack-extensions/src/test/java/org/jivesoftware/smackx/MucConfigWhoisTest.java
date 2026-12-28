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
package org.jivesoftware.smackx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.muc.MucConfigFormManager;
import org.jivesoftware.smackx.muc.MucConfigFormManager.WhoisAllowedBy;
import org.jivesoftware.smackx.muc.MultiUserChatException.MucConfigurationNotSupportedException;
import org.jivesoftware.smackx.muc.MultiUserChatManager;
import org.jivesoftware.smackx.xdata.FormField;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.jivesoftware.util.ConnectionUtils;
import org.jivesoftware.util.Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.EntityBareJid;
import org.jxmpp.jid.JidTestUtil;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests that the 'muc#roomconfig_whois' option can be configured by users of Smack. This test is deliberately not
 * located in the package of {@link MucConfigFormManager}, so that it only compiles if the required API is public.
 */
public class MucConfigWhoisTest extends SmackTestSuite {

    private static final EntityBareJid ROOM = JidCreate.entityBareFromOrThrowUnchecked("room@muc.example.org");

    /**
     * The field as shown in example 'Service Sends Configuration Form' of XEP-0045 § 10.1.3.
     */
    private static final String WHOIS_FIELD =
                    "<field label='Who May Discover Real JIDs?' type='list-single' var='muc#roomconfig_whois'>"
                    + "<option label='Moderators Only'><value>moderators</value></option>"
                    + "<option label='Anyone'><value>anyone</value></option>"
                    + "</field>";

    private final Protocol protocol = new Protocol();

    private static IQ parseIq(String xml) throws XmlPullParserException, IOException, SmackParsingException {
        return PacketParserUtils.parseIQ(PacketParserUtils.getParserFor(xml), XmlEnvironment.EMPTY,
                        JxmppContext.getDefaultContext());
    }

    private MucConfigFormManager getConfigFormManager(String fields) throws XMPPErrorException, SmackException,
                    InterruptedException, XmlPullParserException, IOException, SmackParsingException {
        XMPPConnection connection = ConnectionUtils.createMockedConnection(protocol, JidTestUtil.FULL_JID_1_RESOURCE_1);
        IQ configurationForm = parseIq(
                        "<iq xmlns='jabber:client' from='" + ROOM + "' id='create1' type='result'>"
                        + "<query xmlns='http://jabber.org/protocol/muc#owner'>"
                        + "<x xmlns='jabber:x:data' type='form'>"
                        + "<field type='hidden' var='FORM_TYPE'>"
                        + "<value>http://jabber.org/protocol/muc#roomconfig</value>"
                        + "</field>"
                        + fields
                        + "</x></query></iq>");
        protocol.addResponse(configurationForm);

        return MultiUserChatManager.getInstanceFor(connection).getMultiUserChat(ROOM).getConfigFormManager();
    }

    @ParameterizedTest
    @EnumSource(WhoisAllowedBy.class)
    public void whoisIsSubmitted(WhoisAllowedBy whoisAllowedBy) throws XMPPErrorException, SmackException,
                    InterruptedException, XmlPullParserException, IOException, SmackParsingException {
        MucConfigFormManager configFormManager = getConfigFormManager(WHOIS_FIELD);
        assertTrue(configFormManager.supportsWhoisAllowedBy());

        protocol.addResponse(parseIq(
                        "<iq xmlns='jabber:client' from='" + ROOM + "' id='create2' type='result'/>"));
        configFormManager.setWhoisAllowedBy(whoisAllowedBy).submitConfigurationForm();

        assertEquals(2, protocol.getRequests().size());
        Stanza submittedConfiguration = protocol.getRequests().get(1);
        assertEquals(ROOM, submittedConfiguration.getTo());
        DataForm submittedForm = DataForm.from(submittedConfiguration, MucConfigFormManager.FORM_TYPE);
        assertEquals(DataForm.Type.submit, submittedForm.getType());
        FormField whoisField = submittedForm.getField(MucConfigFormManager.MUC_ROOMCONFIG_WHOIS);
        assertEquals(whoisAllowedBy.toString(), whoisField.getFirstValue());
    }

    @Test
    public void whoisIsNotSupportedWithoutField() throws XMPPErrorException, SmackException, InterruptedException,
                    XmlPullParserException, IOException, SmackParsingException {
        MucConfigFormManager configFormManager = getConfigFormManager("");

        assertFalse(configFormManager.supportsWhoisAllowedBy());
        assertThrows(MucConfigurationNotSupportedException.class,
                        () -> configFormManager.setWhoisAllowedBy(WhoisAllowedBy.anyone));
    }
}
