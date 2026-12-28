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
package org.jivesoftware.smackx.occupant_id;

import static org.jivesoftware.smack.test.util.XmlAssertUtil.assertXmlSimilar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.parsing.SmackParsingException;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.SmackTestUtil;
import org.jivesoftware.smack.test.util.SmackTestUtil.XmlPullParserKind;
import org.jivesoftware.smack.util.PacketParserUtils;
import org.jivesoftware.smack.xml.XmlPullParserException;

import org.jivesoftware.smackx.occupant_id.element.OccupantIdElement;
import org.jivesoftware.smackx.occupant_id.provider.OccupantIdProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.jxmpp.JxmppContext;

public class OccupantIdElementTest extends SmackTestSuite {

    private static final String ID = "dd72603deec90a38ba552f7c68cbcc61bca202cd";

    private static final String OCCUPANT_ID = "<occupant-id xmlns='urn:xmpp:occupant-id:0' id='" + ID + "'/>";

    // XEP-0421 § 3.1, Example 4
    private static final String PRESENCE = "<presence xmlns='jabber:client'"
                    + " from='coven@chat.shakespeare.lit/thirdwitch'"
                    + " id='27C55F89-1C6A-459A-9EB5-77690145D624'"
                    + " to='crone1@shakespeare.lit/desktop'>"
                    + "<x xmlns='http://jabber.org/protocol/muc#user'/>"
                    + OCCUPANT_ID
                    + "</presence>";

    // XEP-0421 § 3.2, Example 6
    private static final String MESSAGE = "<message xmlns='jabber:client'"
                    + " from='coven@chat.shakespeare.lit/thirdwitch'"
                    + " id='hysf1v37'"
                    + " to='crone1@shakespeare.lit/desktop'"
                    + " type='groupchat'>"
                    + "<body>Harpier cries: 'tis time, 'tis time.</body>"
                    + OCCUPANT_ID
                    + "</message>";

    private static OccupantIdElement parse(String xml, XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        return SmackTestUtil.parse(xml, OccupantIdProvider.class, parserKind);
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void presenceOfMucContainsOccupantId(XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        Presence presence = PacketParserUtils.parsePresence(SmackTestUtil.getParserFor(PRESENCE, parserKind),
                        XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());

        assertEquals(ID, OccupantIdElement.from(presence).getId());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void messageOfMucContainsOccupantId(XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        Message message = PacketParserUtils.parseMessage(SmackTestUtil.getParserFor(MESSAGE, parserKind),
                        XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());

        assertEquals(ID, OccupantIdElement.from(message).getId());
        assertXmlSimilar(MESSAGE, message.toXML());
    }

    @Test
    public void stanzaWithoutOccupantId() {
        assertNull(OccupantIdElement.from(StanzaBuilder.buildMessage().build()));
        assertNull(OccupantIdElement.from(StanzaBuilder.buildPresence().build()));
    }

    @Test
    public void serialize() {
        assertXmlSimilar(OCCUPANT_ID, new OccupantIdElement(ID).toXML());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void specialCharactersSurviveRoundTrip(XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        OccupantIdElement occupantId = new OccupantIdElement("a'b\"c<d>&e");

        assertEquals(occupantId, parse(occupantId.toXML().toString(), parserKind));
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void lengthIsNotLimited(XmlPullParserKind parserKind)
                    throws XmlPullParserException, IOException, SmackParsingException {
        // The maximum length specified by XEP-0421 § 4.1 is 128 characters.
        String id = "a".repeat(129);

        assertEquals(id, parse("<occupant-id xmlns='urn:xmpp:occupant-id:0' id='" + id + "'/>", parserKind).getId());
    }

    @ParameterizedTest
    @EnumSource(XmlPullParserKind.class)
    public void missingOrEmptyIdIsRejected(XmlPullParserKind parserKind) {
        assertThrows(IOException.class, () -> parse("<occupant-id xmlns='urn:xmpp:occupant-id:0'/>", parserKind));
        assertThrows(IOException.class, () -> parse("<occupant-id xmlns='urn:xmpp:occupant-id:0' id=''/>", parserKind));
    }

    @Test
    public void nullOrEmptyIdIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new OccupantIdElement(null));
        assertThrows(IllegalArgumentException.class, () -> new OccupantIdElement(""));
    }

    @Test
    public void equalsAndHashCode() {
        OccupantIdElement occupantId = new OccupantIdElement(ID);
        OccupantIdElement same = new OccupantIdElement(ID);

        assertEquals(occupantId, same);
        assertEquals(occupantId.hashCode(), same.hashCode());
        assertNotEquals(occupantId, new OccupantIdElement("other"));
    }

}
