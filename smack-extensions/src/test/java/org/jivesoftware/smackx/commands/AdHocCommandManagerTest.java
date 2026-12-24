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
package org.jivesoftware.smackx.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.PacketParserUtils;

import org.jivesoftware.smackx.commands.packet.AdHocCommandData;
import org.jivesoftware.smackx.commands.packet.AdHocCommandDataBuilder;
import org.jivesoftware.smackx.commands.packet.AdHocCommandDataBuilder.NextStage;
import org.jivesoftware.smackx.commands.packet.AdHocCommandDataBuilder.PreviousStage;
import org.jivesoftware.smackx.xdata.form.SubmitForm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.JxmppContext;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests of the responding side of ad-hoc commands (XEP-0050).
 */
public class AdHocCommandManagerTest extends SmackTestSuite {

    private static final Jid ALICE = JidCreate.fromOrThrowUnchecked("alice@example.org/a");
    private static final Jid ALICE_OTHER_RESOURCE = JidCreate.fromOrThrowUnchecked("alice@example.org/b");
    private static final Jid BOB = JidCreate.fromOrThrowUnchecked("bob@example.org/a");

    private static final String SUBMITTED_FORM = "<x xmlns='jabber:x:data' type='submit'/>";

    private final DummyConnection connection = DummyConnection.newConnectedDummyConnection();
    private final AdHocCommandManager adHocCommandManager = AdHocCommandManager.getInstance(connection);

    private AdHocCommandData send(Jid from, String node, String sessionId, String action, String payload) throws Exception {
        StringBuilder command = new StringBuilder("<command xmlns='http://jabber.org/protocol/commands' node='" + node + "'");
        if (sessionId != null) {
            command.append(" sessionid='" + sessionId + "'");
        }
        if (action != null) {
            command.append(" action='" + action + "'");
        }
        command.append('>' + payload + "</command>");
        IQ request = PacketParserUtils.parseIQ(PacketParserUtils.getParserFor("<iq xmlns='jabber:client' type='set' id='test' from='" + from + "'>"
                        + command + "</iq>"), XmlEnvironment.EMPTY, JxmppContext.getDefaultContext());
        connection.processStanza(request);
        AdHocCommandData response = connection.getSentPacket(10);
        assertNotNull(response, "The request was not answered");
        return response;
    }

    private String startTwoStageCommand() throws Exception {
        adHocCommandManager.registerCommand(TwoStageCommand.NODE, "Two stages", TwoStageCommand::new);
        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, null, "execute", "");
        assertEquals(AdHocCommandData.Status.executing, response.getStatus());
        return response.getSessionId();
    }

    /**
     * The final stage can be requested explicitly, or via the default action, that is, without any action or with
     * 'execute'.
     *
     * @param action the action, or the empty string for none.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = { "complete", "execute", "" })
    public void finalStageIsCompleted(String action) throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, action.isEmpty() ? null : action,
                        SUBMITTED_FORM);
        assertEquals(IQ.Type.result, response.getType());
        assertEquals(AdHocCommandData.Status.completed, response.getStatus());
        assertEquals("with form", response.getNotes().get(0).getValue());
    }

    @Test
    public void actionsAndAllowedActionsReferToEachOther() {
        for (AdHocCommandData.AllowedAction allowedAction : AdHocCommandData.AllowedAction.values()) {
            assertEquals(allowedAction.name(), allowedAction.getAction().name());
            assertSame(allowedAction, allowedAction.getAction().getAllowedAction());
        }
        assertNull(AdHocCommandData.Action.execute.getAllowedAction());
        assertNull(AdHocCommandData.Action.cancel.getAllowedAction());
    }

    private static void assertError(StanzaError.Condition condition, SpecificErrorCondition specificCondition,
                    AdHocCommandData response) {
        assertEquals(IQ.Type.error, response.getType());
        assertEquals(condition, response.getError().getCondition());
        assertEquals(specificCondition, AbstractAdHocCommand.getSpecificErrorCondition(response.getError()));
    }

    /**
     * A session is only valid between one requester and one responder, hence nobody else must be able to continue it.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void sessionBelongsToRequester() throws Exception {
        String sessionId = startTwoStageCommand();

        for (Jid other : new Jid[] { BOB, ALICE_OTHER_RESOURCE }) {
            for (String action : new String[] { "complete", "cancel" }) {
                AdHocCommandData response = send(other, TwoStageCommand.NODE, sessionId, action, SUBMITTED_FORM);
                assertError(StanzaError.Condition.bad_request, SpecificErrorCondition.badSessionid, response);
            }
        }

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "complete", SUBMITTED_FORM);
        assertEquals(AdHocCommandData.Status.completed, response.getStatus());
    }

    @Test
    public void sessionBelongsToNode() throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, "other-node", sessionId, "complete", SUBMITTED_FORM);
        assertError(StanzaError.Condition.bad_request, SpecificErrorCondition.badSessionid, response);
    }

    /**
     * Only commands which are executing have a session. Otherwise every request would occupy memory.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void sessionsAreOnlyKeptWhileExecuting() throws Exception {
        adHocCommandManager.registerCommand("single-stage", "Single stage",
                        (node, name, id) -> new AdHocCommandHandler.SingleStage(node, name, id) {
                            @Override
                            protected AdHocCommandData executeSingleStage(AdHocCommandDataBuilder response) {
                                return response.build();
                            }
                        });
        assertEquals(AdHocCommandData.Status.completed, send(ALICE, "single-stage", null, null, "").getStatus());
        assertEquals(0, adHocCommandManager.getSessionCount());

        String sessionId = startTwoStageCommand();
        assertEquals(1, adHocCommandManager.getSessionCount());

        AdHocCommandData refused = send(BOB, TwoStageCommand.NODE, null, "execute", "");
        assertError(StanzaError.Condition.forbidden, null, refused);
        assertNull(refused.getSessionId());
        assertEquals(1, adHocCommandManager.getSessionCount());

        send(ALICE, TwoStageCommand.NODE, sessionId, "complete", SUBMITTED_FORM);
        assertEquals(0, adHocCommandManager.getSessionCount());

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "complete", SUBMITTED_FORM);
        assertError(StanzaError.Condition.bad_request, SpecificErrorCondition.badSessionid, response);
    }

    @Test
    public void cancelIsAnsweredAndEndsSession() throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "cancel", "");
        assertEquals(IQ.Type.result, response.getType());
        assertEquals(AdHocCommandData.Status.canceled, response.getStatus());
        assertEquals(0, adHocCommandManager.getSessionCount());
    }

    @Test
    public void stageWithoutFormIsAnswered() throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "complete", "");
        assertEquals(AdHocCommandData.Status.completed, response.getStatus());
        assertEquals("without form", response.getNotes().get(0).getValue());
    }

    @Test
    public void formWhichIsNotSubmittedIsRejected() throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "complete",
                        "<x xmlns='jabber:x:data' type='cancel'/>");
        assertError(StanzaError.Condition.bad_request, SpecificErrorCondition.badPayload, response);
    }

    @Test
    public void exceptionOfHandlerIsAnsweredWithError() throws Exception {
        String sessionId = startTwoStageCommand();

        AdHocCommandData response = send(ALICE, TwoStageCommand.NODE, sessionId, "next", SUBMITTED_FORM);
        assertError(StanzaError.Condition.internal_server_error, null, response);
    }

    private static class TwoStageCommand extends AdHocCommandHandler {

        private static final String NODE = "two-stages";

        TwoStageCommand(String node, String name, String sessionId) {
            super(node, name, sessionId);
        }

        @Override
        public boolean hasPermission(Jid jid) {
            return ALICE.equals(jid);
        }

        @Override
        protected AdHocCommandData execute(AdHocCommandDataBuilder response) {
            return response.setStatusExecuting(PreviousStage.none, NextStage.isFinal).build();
        }

        @Override
        protected AdHocCommandData next(AdHocCommandDataBuilder response, SubmitForm submittedForm) {
            throw new UnsupportedOperationException("Deliberately thrown by test");
        }

        @Override
        protected AdHocCommandData complete(AdHocCommandDataBuilder response, SubmitForm submittedForm) {
            String note = submittedForm == null ? "without form" : "with form";
            return response.addNote(new AdHocCommandNote(AdHocCommandNote.Type.info, note)).build();
        }

        @Override
        protected AdHocCommandData prev(AdHocCommandDataBuilder response) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void cancel() {
        }
    }
}
