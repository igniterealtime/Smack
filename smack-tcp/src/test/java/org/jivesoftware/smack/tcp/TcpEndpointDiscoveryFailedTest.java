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
package org.jivesoftware.smack.tcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.ConnectionConfiguration.DnssecMode;
import org.jivesoftware.smack.SmackException.NoEndpointsDiscoveredException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.DNSUtil;
import org.jivesoftware.smack.util.dns.DNSResolver;
import org.jivesoftware.smack.util.rce.RemoteConnectionEndpointLookupFailure;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;
import org.minidns.dnsname.DnsName;
import org.minidns.record.SRV;

public class TcpEndpointDiscoveryFailedTest extends SmackTestSuite {

    private static final String HOST = "xmpp.example.org";
    private static final String REASON = "Deliberately thrown by test";

    /**
     * A resolver where every lookup fails.
     */
    private static final class FailingResolver extends DNSResolver {
        private FailingResolver() {
            super(false);
        }

        @Override
        protected List<SRV> lookupSrvRecords0(DnsName name, List<RemoteConnectionEndpointLookupFailure> lookupFailures,
                        DnssecMode dnssecMode) {
            return Collections.emptyList();
        }

        @Override
        protected List<InetAddress> lookupHostAddress0(DnsName name,
                        List<RemoteConnectionEndpointLookupFailure> lookupFailures, DnssecMode dnssecMode) {
            lookupFailures.add(new RemoteConnectionEndpointLookupFailure.DnsLookupFailure(name,
                            new UnknownHostException(REASON)));
            return null;
        }
    }

    private static ModularXmppClientToServerConnection createConnection() throws XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setUsernameAndPassword("user", "password")
                        .setXmppDomain("example.org")
                        .setHost(HOST);
        builder.removeAllModules().addModule(XmppTcpTransportModuleDescriptor.class);
        return new ModularXmppClientToServerConnection(builder.build());
    }

    @Test
    public void connectReportsWhyLookupFailed() throws XmppStringprepException {
        DNSResolver previousResolver = DNSUtil.getDNSResolver();
        DNSUtil.setDNSResolver(new FailingResolver());
        try {
            ModularXmppClientToServerConnection connection = createConnection();
            NoEndpointsDiscoveredException exception = assertThrows(NoEndpointsDiscoveredException.class,
                            connection::connect);

            assertEquals(1, exception.getLookupFailures().size());
            String message = exception.getMessage();
            assertTrue(message.contains(HOST), message);
            assertTrue(message.contains(REASON), message);
        } finally {
            // It is not possible to unset the resolver.
            if (previousResolver != null) {
                DNSUtil.setDNSResolver(previousResolver);
            }
        }
    }

    /**
     * A resolver returns no addresses, but also does not report a failure, if the DNS name exists but has no A or AAAA
     * resource records. This can not be tested using connect(), because RemoteXmppTcpConnectionEndpoints.lookup()
     * asserts that this does not happen, and assertions are enabled when running the tests.
     *
     * @throws XmppStringprepException if the provided string is invalid.
     */
    @Test
    public void stringRepresentationIsNotEmptyWithoutLookupFailures() throws XmppStringprepException {
        XmppTcpTransportModule module = createConnection().getConnectionModuleFor(XmppTcpTransportModuleDescriptor.class);
        XmppTcpTransportModule.XmppTcpNioTransport transport = module.getTransport();

        assertEquals("The DNS lookup returned no IP address, but did not report a failure either",
                        transport.new TcpEndpointDiscoveryFailed(Collections.emptyList()).toString());
    }
}
