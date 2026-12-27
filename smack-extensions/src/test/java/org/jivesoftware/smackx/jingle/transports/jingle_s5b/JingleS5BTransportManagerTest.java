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
package org.jivesoftware.smackx.jingle.transports.jingle_s5b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.bytestreams.socks5.packet.Bytestream;
import org.jivesoftware.smackx.disco.DiscoServerConnection;
import org.jivesoftware.smackx.disco.packet.DiscoverItems;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.Jid;

public class JingleS5BTransportManagerTest extends SmackTestSuite {

    @Test
    public void streamHostsAreQueriedOnDemandAndOncePerSession() throws Exception {
        DiscoServerConnection connection = new DiscoServerConnection();
        Jid proxy = connection.addProxy("proxy.example.org");
        JingleS5BTransportManager manager = JingleS5BTransportManager.getInstanceFor(connection);

        connection.connect();
        for (int session = 1; session <= 2; session++) {
            connection.requests.clear();
            connection.login();
            assertEquals(0, connection.countRequests(DiscoverItems.class));
            assertEquals(0, connection.countRequests(Bytestream.class));

            for (int i = 0; i < 2; i++) {
                assertEquals(1, manager.getAvailableStreamHosts().size());
                assertEquals(proxy, manager.getAvailableStreamHosts().get(0).getJID());
            }
            assertEquals(1, connection.countRequests(DiscoverItems.class));
            assertEquals(1, connection.countRequests(Bytestream.class));

            // Note that DummyConnection stays connected, only the login is reset.
            connection.disconnect();
        }
    }

    @Test
    public void interruptedQueryIsNotCached() throws Exception {
        DiscoServerConnection connection = new DiscoServerConnection();
        connection.addProxy("proxy.example.org");
        JingleS5BTransportManager manager = JingleS5BTransportManager.getInstanceFor(connection);
        connection.connect();
        connection.login();

        connection.streamHostsRequestHandler = () -> Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, manager::getAvailableStreamHosts);

        connection.streamHostsRequestHandler = null;
        assertEquals(1, manager.getAvailableStreamHosts().size());
    }

    @Test
    public void queryOfPreviousSessionDoesNotAffectCurrentSession() throws Exception {
        DiscoServerConnection connection = new DiscoServerConnection();
        connection.addProxy("proxy.example.org");
        connection.setReplyTimeout(100);
        JingleS5BTransportManager manager = JingleS5BTransportManager.getInstanceFor(connection);
        connection.connect();
        connection.login();

        // A new session is established while waiting for the response, which never arrives.
        connection.streamHostsRequestHandler = () -> {
            connection.disconnect();
            try {
                connection.login();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        assertEquals(0, manager.getAvailableStreamHosts().size());

        connection.streamHostsRequestHandler = null;
        assertEquals(1, manager.getAvailableStreamHosts().size());
    }
}
