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
package org.jivesoftware.smackx.disco;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.jivesoftware.smackx.bytestreams.socks5.Socks5BytestreamManager;
import org.jivesoftware.smackx.disco.packet.DiscoverInfo;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jxmpp.jid.Jid;

public class FindServicesTest extends SmackTestSuite {

    private DiscoServerConnection connection;
    private ServiceDiscoveryManager serviceDiscoveryManager;

    @BeforeEach
    public void connect() throws Exception {
        connection = new DiscoServerConnection();
        serviceDiscoveryManager = ServiceDiscoveryManager.getInstanceFor(connection);
        connection.connect();
        connection.login();
        connection.requests.clear();
    }

    private static long millisSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private List<Jid> findServices(boolean stopOnFirst, Map<Jid, Exception> encounteredExceptions) throws Exception {
        List<Jid> services = new ArrayList<>();
        for (DiscoverInfo info : serviceDiscoveryManager.findServicesDiscoverInfo(DiscoServerConnection.FEATURE,
                        stopOnFirst, false, encounteredExceptions)) {
            services.add(info.getFrom());
        }
        return services;
    }

    @Test
    public void timeoutsOfUnresponsiveServicesDoNotAddUp() throws Exception {
        for (int i = 0; i < 3; i++) {
            connection.addService("unresponsive" + i + ".example.org", false);
        }
        // The response of this service arrives long before the timeouts of the previous services have elapsed.
        Jid service = connection.addService("service.example.org", true);

        Map<Jid, Exception> encounteredExceptions = new HashMap<>();
        long start = System.nanoTime();
        List<Jid> services = findServices(false, encounteredExceptions);
        long elapsed = millisSince(start);

        assertEquals(List.of(service), services);
        assertEquals(3, encounteredExceptions.size());
        for (Exception exception : encounteredExceptions.values()) {
            assertInstanceOf(NoResponseException.class, exception);
            assertTrue(exception.getMessage().contains(DiscoServerConnection.REPLY_TIMEOUT + "ms"), exception.getMessage());
        }
        assertTrue(elapsed < 3 * DiscoServerConnection.REPLY_TIMEOUT, "Took " + elapsed + " ms");
    }

    @Test
    public void servicesAreInTheOrderOfTheItems() throws Exception {
        List<Jid> expected = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            expected.add(connection.addService("service" + i + ".example.org", true));
        }
        connection.holdBackResponses = 5;

        assertEquals(expected, findServices(false, null));
        assertEquals(expected.subList(0, 1), findServices(true, null));
    }

    @Test
    public void stopOnFirstDoesNotWaitForSubsequentServices() throws Exception {
        Jid service = connection.addService("service.example.org", true);
        connection.addService("unresponsive.example.org", false);
        int replyTimeout = 30 * 1000;
        connection.setReplyTimeout(replyTimeout);

        long start = System.nanoTime();
        List<Jid> services = findServices(true, null);
        long elapsed = millisSince(start);

        assertEquals(List.of(service), services);
        assertTrue(elapsed < replyTimeout, "Took " + elapsed + " ms");
    }

    @Test
    public void numberOfConcurrentQueriesIsLimited() throws Exception {
        List<Jid> expected = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            expected.add(connection.addService("service" + i + ".example.org", true));
        }

        assertEquals(expected.subList(0, 1), findServices(true, null));
        // One query is sent to the server itself.
        assertEquals(1 + 16, connection.countRequests(DiscoverInfo.class));

        assertEquals(expected, findServices(false, null));
    }

    @Test
    public void socks5ProxiesAreDeterminedConcurrently() throws Exception {
        for (int i = 0; i < 3; i++) {
            connection.addService("unresponsive" + i + ".example.org", false);
        }
        connection.addService("service.example.org", true);
        Jid proxy = connection.addProxy("proxy.example.org");
        Socks5BytestreamManager socks5BytestreamManager = Socks5BytestreamManager.getBytestreamManager(connection);

        long start = System.nanoTime();
        List<Jid> proxies = socks5BytestreamManager.determineProxies();
        long elapsed = millisSince(start);

        assertEquals(List.of(proxy), proxies);
        assertTrue(elapsed < 3 * DiscoServerConnection.REPLY_TIMEOUT, "Took " + elapsed + " ms");

        // Everything but the proxy is now blacklisted.
        connection.requests.clear();
        assertEquals(List.of(proxy), socks5BytestreamManager.determineProxies());
        assertEquals(1, connection.countRequests(DiscoverInfo.class));
    }
}
