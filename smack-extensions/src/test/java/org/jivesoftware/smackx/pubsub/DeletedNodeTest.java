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
package org.jivesoftware.smackx.pubsub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.packet.ErrorIQ;
import org.jivesoftware.smack.packet.IQ;
import org.jivesoftware.smack.packet.StanzaError;
import org.jivesoftware.smack.packet.StanzaError.Condition;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.disco.packet.DiscoverInfo;
import org.jivesoftware.smackx.pubsub.form.ConfigureForm;
import org.jivesoftware.smackx.pubsub.packet.PubSub;
import org.jivesoftware.smackx.xdata.packet.DataForm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests that the {@link PubSubManager} forgets nodes that were deleted by somebody else.
 */
public class DeletedNodeTest extends SmackTestSuite {

    private static final String NODE = "princely_musings";

    private PubSubServiceConnection connection;
    private PubSubManager manager;

    @BeforeEach
    public void setUp() throws SmackException, IOException, XMPPException, InterruptedException {
        connection = new PubSubServiceConnection();
        connection.connect();
        manager = new PubSubManager(connection, PubSubManagerTest.DUMMY_PUBSUB_SERVICE);
    }

    @Test
    public void deletedNodeIsCreatedAgainTest() throws SmackException, XMPPException, InterruptedException {
        LeafNode[] node = { manager.getOrCreateLeafNode(NODE) };
        assertEquals(Arrays.asList("info", "create"), connection.takeRequests());

        ConfigureForm form = new ConfigureForm(DataForm.builder(DataForm.Type.form)
                        .setFormType(ConfigureForm.FORM_TYPE).build());
        Executable[] requests = {
            () -> node[0].getNodeConfiguration(),
            () -> node[0].sendConfigurationForm(form.getFillableForm()),
            () -> node[0].getItems(),
            () -> node[0].getItems(1),
            () -> node[0].publish(),
            () -> node[0].publish(new Item("1")),
            () -> node[0].deleteAllItems(),
            () -> node[0].subscribe(JidTestUtil.DUMMY_AT_EXAMPLE_ORG),
            () -> node[0].getSubscriptionsAsOwner(),
            () -> node[0].getAffiliationsAsOwner(),
            () -> manager.tryToPublishAndPossibleAutoCreate(NODE, new Item("1")),
        };
        for (Executable request : requests) {
            // The node is cached.
            assertSame(node[0], manager.getOrCreateLeafNode(NODE));
            assertEquals(Collections.emptyList(), connection.takeRequests());

            connection.nodes.remove(NODE);
            assertFails(Condition.item_not_found, request);
            assertEquals(Collections.singletonList("pubsub"), connection.takeRequests());

            LeafNode newNode = manager.getOrCreateLeafNode(NODE);
            assertEquals(Arrays.asList("info", "create"), connection.takeRequests());
            assertNotSame(node[0], newNode);
            node[0] = newNode;
        }
    }

    @Test
    public void existingNodeStaysCachedTest() throws SmackException, XMPPException, InterruptedException {
        LeafNode node = manager.getOrCreateLeafNode(NODE);

        assertFails(Condition.item_not_found, () -> node.getItems(Collections.singleton("unknown")));
        assertFails(Condition.item_not_found, () -> node.deleteItem("unknown"));
        connection.error = Condition.forbidden;
        assertFails(Condition.forbidden, () -> node.getNodeConfiguration());
        connection.takeRequests();

        assertSame(node, manager.getOrCreateLeafNode(NODE));
        assertEquals(Collections.emptyList(), connection.takeRequests());
    }

    private static void assertFails(Condition condition, Executable request) {
        XMPPErrorException exception = assertThrows(XMPPErrorException.class, request);
        assertEquals(condition, exception.getStanzaError().getCondition());
    }

    /**
     * A connection to a PubSub service whose nodes have no items.
     */
    private static final class PubSubServiceConnection extends DummyConnection {

        private final Set<String> nodes = new HashSet<>();
        private final List<String> requests = new ArrayList<>();

        /**
         * The error returned for requests of existing nodes.
         */
        private Condition error = Condition.item_not_found;

        private List<String> takeRequests() {
            List<String> result = new ArrayList<>(requests);
            requests.clear();
            return result;
        }

        @Override
        protected void sendInternal(TopLevelStreamElement element) {
            IQ request = (IQ) element;
            IQ response;
            if (request instanceof DiscoverInfo) {
                requests.add("info");
                if (nodes.contains(((DiscoverInfo) request).getNode())) {
                    response = DiscoverInfo.builder(request.getStanzaId())
                                    .ofType(IQ.Type.result)
                                    .from(request.getTo())
                                    .addIdentity(new DiscoverInfo.Identity("pubsub", null, "leaf"))
                                    .build();
                } else {
                    response = createError(request, Condition.item_not_found);
                }
            } else {
                NodeExtension create = ((PubSub) request).getExtension(PubSubElementType.CREATE);
                if (create != null) {
                    requests.add("create");
                    nodes.add(create.getNode());
                    response = IQ.createResultIQ(request);
                } else {
                    requests.add("pubsub");
                    response = createError(request, nodes.contains(NODE) ? error : Condition.item_not_found);
                }
            }
            processStanza(response);
        }

        private static ErrorIQ createError(IQ request, Condition condition) {
            return IQ.createErrorResponse(request, StanzaError.getBuilder(condition).build());
        }
    }
}
