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
package org.jivesoftware.smackx.ox_im;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.PresenceBuilder;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.roster.AbstractPresenceEventListener;
import org.jivesoftware.smack.roster.Roster;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.SHA1;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.jivesoftware.smackx.caps.EntityCapsManager;
import org.jivesoftware.smackx.caps.packet.CapsExtension;
import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.disco.packet.DiscoverInfoBuilder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jxmpp.jid.BareJid;
import org.jxmpp.jid.FullJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.impl.JidCreate;

/**
 * Tests if it is determined correctly whether a contact supports OX-IM.
 */
@Timeout(120)
public class OxSupportTest extends SmackTestSuite {

    private static final BareJid BOB = JidCreate.bareFromOrThrowUnchecked("bob@example.org");
    private static final Jid PHONE = JidCreate.fromOrThrowUnchecked("bob@example.org/phone");
    private static final Jid LAPTOP = JidCreate.fromOrThrowUnchecked("bob@example.org/laptop");
    private static final Jid TABLET = JidCreate.fromOrThrowUnchecked("bob@example.org/tablet");

    private enum Answer {
        SUPPORTED, NOT_SUPPORTED, ERROR, NONE
    }

    private DiscoTestConnection connection;
    private OXInstantMessagingManager manager;

    private final BlockingQueue<Jid> processedPresences = new LinkedBlockingQueue<>();

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        connection = new DiscoTestConnection();
        Roster roster = Roster.getInstanceFor(connection);
        roster.setRosterLoadedAtLogin(false);
        roster.addPresenceEventListener(new AbstractPresenceEventListener() {
            @Override
            public void presenceAvailable(FullJid address, Presence availablePresence) {
                processedPresences.add(address);
            }

            @Override
            public void presenceUnavailable(FullJid address, Presence presence) {
                processedPresences.add(address);
            }
        });
        connection.connect();
        connection.login();
        manager = OXInstantMessagingManager.getInstanceFor(connection);
        // The server responds if the account itself is asked.
        connection.answers.put(BOB, Answer.NOT_SUPPORTED);
    }

    @AfterEach
    public void clearCaps() {
        EntityCapsManager.clearMemoryCache();
    }

    @Test
    public void resourceSupportsOxTest() throws SmackException, XMPPException, InterruptedException {
        addResource(PHONE, Answer.SUPPORTED);
        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));
        assertEquals(Collections.singletonList(PHONE), connection.takeRequests());
    }

    @Test
    public void onlyOneResourceSupportsOxTest() throws SmackException, XMPPException, InterruptedException {
        addResource(PHONE, Answer.NOT_SUPPORTED);
        addResource(LAPTOP, Answer.SUPPORTED);
        addResource(TABLET, Answer.ERROR);
        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));
    }

    @Test
    public void noResourceSupportsOxTest() throws SmackException, XMPPException, InterruptedException {
        addResource(PHONE, Answer.NOT_SUPPORTED);
        addResource(TABLET, Answer.ERROR);
        assertFalse(manager.contactSupportsOxInstantMessaging(BOB));
        assertEquals(new HashSet<>(Arrays.asList(PHONE, TABLET)), new HashSet<>(connection.takeRequests()));
    }

    @Test
    public void resourceDoesNotRespondTest() throws SmackException, XMPPException, InterruptedException {
        connection.setReplyTimeout(100);
        addResource(PHONE, Answer.NONE);
        addResource(TABLET, Answer.NOT_SUPPORTED);
        assertThrows(SmackException.NoResponseException.class, () -> manager.contactSupportsOxInstantMessaging(BOB));

        addResource(LAPTOP, Answer.SUPPORTED);
        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));
    }

    @Test
    public void unavailableResourceIsNotAskedTest() throws SmackException, XMPPException, InterruptedException {
        addResource(PHONE, Answer.SUPPORTED);
        addResource(LAPTOP, Answer.NOT_SUPPORTED);
        processPresence(StanzaBuilder.buildPresence().from(PHONE).ofType(Presence.Type.unavailable));
        assertFalse(manager.contactSupportsOxInstantMessaging(BOB));
        assertEquals(Collections.singletonList(LAPTOP), connection.takeRequests());
    }

    /**
     * For example, a component responds itself, and it may not send a presence.
     *
     * @throws SmackException if the test fails.
     * @throws XMPPException if the test fails.
     * @throws InterruptedException if the test fails.
     */
    @Test
    public void contactIsAskedWithoutAvailableResourceTest() throws SmackException, XMPPException, InterruptedException {
        assertFalse(manager.contactSupportsOxInstantMessaging(BOB));

        connection.answers.put(BOB, Answer.SUPPORTED);
        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));

        connection.answers.put(BOB, Answer.ERROR);
        assertThrows(XMPPException.XMPPErrorException.class, () -> manager.contactSupportsOxInstantMessaging(BOB));

        assertEquals(Arrays.asList(BOB, BOB, BOB), connection.takeRequests());
    }

    @Test
    public void entityCapsAreUsedTest() throws SmackException, XMPPException, InterruptedException {
        // See XEP-0115 § 5.1.
        String version = Base64.encodeToString(SHA1.bytes(
                        "client/phone//<urn:xmpp:openpgp:im:0<".getBytes(StandardCharsets.UTF_8)));
        connection.answers.put(PHONE, Answer.SUPPORTED);
        processPresence(StanzaBuilder.buildPresence().from(PHONE)
                        .addExtension(new CapsExtension("https://example.org/client", version, "sha-1")));
        while (EntityCapsManager.getNodeVersionByJid(PHONE) == null) {
            Thread.sleep(10);
        }

        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));
        assertEquals(Collections.singletonList(PHONE), connection.takeRequests());
        assertTrue(manager.contactSupportsOxInstantMessaging(BOB));
        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    private void addResource(Jid resource, Answer answer) throws InterruptedException {
        connection.answers.put(resource, answer);
        processPresence(StanzaBuilder.buildPresence().from(resource));
    }

    private void processPresence(PresenceBuilder presenceBuilder) throws InterruptedException {
        Presence presence = presenceBuilder.build();
        connection.processStanza(presence);
        assertEquals(presence.getFrom(), processedPresences.poll(30, TimeUnit.SECONDS));
    }

    /**
     * A connection that answers service discovery requests.
     */
    private static final class DiscoTestConnection extends DummyConnection {

        private final Map<Jid, Answer> answers = new HashMap<>();

        private final List<Jid> requests = new ArrayList<>();

        private List<Jid> takeRequests() {
            List<Jid> result = new ArrayList<>(requests);
            requests.clear();
            return result;
        }

        @Override
        protected void sendInternal(TopLevelStreamElement element) {
            if (!(element instanceof DiscoverInfo)) {
                return;
            }
            DiscoverInfo request = (DiscoverInfo) element;
            if (request.getType() != IQ.Type.get) {
                return;
            }

            requests.add(request.getTo());
            Answer answer = answers.get(request.getTo());
            if (answer == null || answer == Answer.NONE) {
                return;
            }
            if (answer == Answer.ERROR) {
                processStanza(IQ.createErrorResponse(request, StanzaError.Condition.service_unavailable));
                return;
            }

            DiscoverInfoBuilder response = DiscoverInfo.builder(request.getStanzaId())
                            .ofType(IQ.Type.result)
                            .from(request.getTo())
                            .to(request.getFrom())
                            .setNode(request.getNode())
                            .addIdentity(new DiscoverInfo.Identity("client", "phone"));
            if (answer == Answer.SUPPORTED) {
                response.addFeature("urn:xmpp:openpgp:im:0");
            }
            processStanza(response.build());
        }
    }
}
