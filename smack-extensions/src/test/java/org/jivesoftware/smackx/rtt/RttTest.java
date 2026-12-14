/*
 *
 * Copyright 2026 Edward Tie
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
package org.jivesoftware.smackx.rtt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.test.util.ElementParserUtils;
import org.jivesoftware.smack.test.util.TestUtils;

import org.jivesoftware.smackx.rtt.packet.RttElement;
import org.jivesoftware.smackx.rtt.packet.RttElement.Action;

import org.junit.jupiter.api.Test;

public class RttTest {

    @Test
    public void updatesRoundTripAndCountUnicodeCodePoints() throws Exception {
        RttDraft draft = new RttDraft();
        RttElement first = parseRtt("seq='2147483647' event='new'", "<t>A&#x1F44B;&amp;</t>");
        assertEquals(RttElement.Event.newMessage, first.getEvent());
        assertTrue(draft.apply(first));
        assertEquals("A\uD83D\uDC4B&", draft.getText());

        RttElement edit = parseRtt("seq='0' id='earlier-message'", "<e p='2'/><t p='1'>B</t><w n='10'/>");
        RttElement roundTrip = RttElement.from(parseMessage(edit.toXML().toString()));
        assertNotNull(roundTrip);
        assertEquals("earlier-message", roundTrip.getId());
        assertEquals(10, roundTrip.getActions().get(2).getLength());
        assertTrue(draft.apply(roundTrip));
        assertEquals("AB&", draft.getText());
    }

    @Test
    public void duplicateGapResetAndCancelAffectOnlyOneDraft() throws Exception {
        RttDraft desktop = new RttDraft();
        RttDraft phone = new RttDraft();
        RttElement desktopStart = parseRtt("seq='5' event='new'", "<t>Desktop</t>");
        desktop.apply(desktopStart);
        phone.apply(parseRtt("seq='15' event='new'", "<t>Phone</t>"));
        assertTrue(desktop.apply(parseRtt("seq='6'", "<t>!</t>")));
        assertFalse(desktop.apply(parseRtt("seq='6'", "<t>duplicate</t>")));
        assertTrue(desktop.isSynchronized());

        assertFalse(desktop.apply(parseRtt("seq='8'", "<t>gap</t>")));
        assertFalse(desktop.apply(parseRtt("seq='7'", "<t>late</t>")));
        assertEquals("Desktop!", desktop.getText());
        assertFalse(desktop.isSynchronized());
        assertTrue(desktop.apply(parseRtt("seq='9' event='reset'", "<t>Recovered</t>")));
        assertEquals("Recovered", desktop.getText());
        assertTrue(desktop.apply(parseRtt("seq='0' event='cancel'", "")));
        assertEquals("", desktop.getText());

        assertTrue(phone.apply(parseRtt("seq='16'", "<t> continues</t>")));
        assertEquals("Phone continues", phone.getText());
    }

    @Test
    public void unsupportedOrMalformedRttDoesNotHideTheFinalMessage() throws Exception {
        Message unknown = parseMessage("<rtt xmlns='urn:xmpp:rtt:0' seq='1' event='future'/><body>Final</body>");
        assertNull(RttElement.from(unknown));
        assertEquals("Final", unknown.getBody());

        Message malformed = parseMessage("<rtt xmlns='urn:xmpp:rtt:0' seq='1'><e n='invalid'/></rtt><body>Final</body>");
        assertNull(RttElement.from(malformed));
        assertEquals("Final", malformed.getBody());

        Message nested = parseMessage("<rtt xmlns='urn:xmpp:rtt:0' seq='1'><t><child/></t></rtt><body>Final</body>");
        assertNull(RttElement.from(nested));
        assertEquals("Final", nested.getBody());
    }

    @Test
    public void composerSendsEditsAndRefreshesTheWholeDraft() {
        RttComposer composer = new RttComposer();
        RttDraft draft = new RttDraft();
        assertNull(composer.update(""));
        assertTrue(draft.apply(composer.update("A\uD83D\uDC4BB")));
        assertTrue(draft.apply(composer.update("A\uD83D\uDC4DC")));
        assertEquals("A\uD83D\uDC4DC", draft.getText());
        assertNull(composer.update(draft.getText()));

        composer.update("Dropped update");
        assertFalse(draft.apply(composer.update("Recovered")));
        assertTrue(draft.apply(composer.refresh()));
        assertEquals("Recovered", draft.getText());

        composer.clear();
        assertNull(composer.refresh());
        assertEquals(RttElement.Event.newMessage, composer.update("New draft").getEvent());
    }

    @Test
    public void clipsNegativeActionAttributesWithoutLosingSynchronization() throws Exception {
        RttDraft draft = new RttDraft();
        assertTrue(draft.apply(parseRtt("seq='5' event='new'", "<t>A</t>")));
        RttElement edit = parseRtt("seq='6'", "<t p='-1'>X</t><e p='-2' n='1'/><e n='-3'/><w n='-4'/>");
        assertEquals(0, edit.getActions().get(0).getPosition().intValue());
        assertEquals(0, edit.getActions().get(1).getPosition().intValue());
        assertEquals(0, edit.getActions().get(2).getLength());
        assertEquals(0, edit.getActions().get(3).getLength());
        assertTrue(draft.apply(edit));
        assertEquals("XA", draft.getText());

        Message negativeSequence = parseMessage("<rtt xmlns='urn:xmpp:rtt:0' seq='-1'><t>Z</t></rtt>");
        assertNull(RttElement.from(negativeSequence));
        assertTrue(draft.apply(parseRtt("seq='7'", "<t>Y</t>")));
        assertEquals("XAY", draft.getText());
    }

    @Test
    public void actionsAreCopiedAndRejectNullEntries() {
        List<Action> actions = new ArrayList<>();
        actions.add(Action.insert(null, "A"));
        RttElement rtt = new RttElement(1, RttElement.Event.newMessage, null, actions);
        actions.clear();
        assertEquals(1, rtt.getActions().size());
        assertThrows(UnsupportedOperationException.class, () -> rtt.getActions().clear());
        assertThrows(NullPointerException.class,
                () -> new RttElement(1, RttElement.Event.newMessage, null, Collections.singletonList(null)));
    }

    private static RttElement parseRtt(String attributes, String actions) throws Exception {
        Message message = parseMessage("<rtt xmlns='urn:xmpp:rtt:0' " + attributes + ">" + actions + "</rtt>");
        RttElement element = RttElement.from(message);
        assertNotNull(element);
        return element;
    }

    private static Message parseMessage(String contents) throws Exception {
        return ElementParserUtils.parseMessage(TestUtils.getMessageParser(
                "<message xmlns='jabber:client' from='sender@example.org/desktop' type='chat'>" + contents + "</message>"));
    }
}
