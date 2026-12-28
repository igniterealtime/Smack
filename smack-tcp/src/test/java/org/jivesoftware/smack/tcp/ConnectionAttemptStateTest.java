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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.jivesoftware.smack.ConnectionConfiguration.DnssecMode;
import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException.EndpointConnectionException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.fsm.StateMachineException.SmackStateGraphDeadEndException;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.DNSUtil;
import org.jivesoftware.smack.util.dns.DNSResolver;
import org.jivesoftware.smack.util.rce.RemoteConnectionEndpointLookupFailure;
import org.jivesoftware.smack.util.rce.RemoteConnectionException;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;
import org.minidns.dnsname.DnsName;
import org.minidns.record.SRV;

public class ConnectionAttemptStateTest extends SmackTestSuite {

    private static final int REPLY_TIMEOUT = 10 * 1000;

    private final BlockingQueue<TcpHostEvent.ConnectionToHostFailedEvent> failedEvents = new LinkedBlockingQueue<>();

    private static final class FixedAddressesResolver extends DNSResolver {
        private final List<InetAddress> addresses;

        private FixedAddressesResolver(List<InetAddress> addresses) {
            super(false);
            this.addresses = addresses;
        }

        @Override
        protected List<SRV> lookupSrvRecords0(DnsName name, List<RemoteConnectionEndpointLookupFailure> lookupFailures,
                        DnssecMode dnssecMode) {
            return Collections.emptyList();
        }

        @Override
        protected List<InetAddress> lookupHostAddress0(DnsName name,
                        List<RemoteConnectionEndpointLookupFailure> lookupFailures, DnssecMode dnssecMode) {
            return addresses;
        }
    }

    private static InetAddress ipv4Loopback() throws UnknownHostException {
        return InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 });
    }

    /**
     * Nothing listens on this address in the tests. If the host does not support IPv6, then connecting to it also fails.
     */
    private static InetAddress ipv6Loopback() throws UnknownHostException {
        byte[] address = new byte[16];
        address[15] = 1;
        return InetAddress.getByAddress(address);
    }

    private ModularXmppClientToServerConnection createConnection(int port) throws XmppStringprepException {
        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setUsernameAndPassword("user", "password")
                        .setXmppDomain("example.org")
                        .setHost("xmpp.example.org")
                        .setPort(port)
                        .setSecurityMode(SecurityMode.disabled);
        builder.removeAllModules().addModule(XmppTcpTransportModuleDescriptor.class);

        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(REPLY_TIMEOUT);
        connection.addConnectionStateMachineListener((event, c) -> {
            if (event instanceof TcpHostEvent.ConnectionToHostFailedEvent) {
                failedEvents.add((TcpHostEvent.ConnectionToHostFailedEvent) event);
            }
        });
        return connection;
    }

    private interface ThrowingRunnable {
        void run() throws IOException, InterruptedException;
    }

    private static void withAddresses(List<InetAddress> addresses, ThrowingRunnable runnable)
                    throws IOException, InterruptedException {
        DNSResolver previousResolver = DNSUtil.getDNSResolver();
        DNSUtil.setDNSResolver(new FixedAddressesResolver(addresses));
        try {
            runnable.run();
        } finally {
            // It is not possible to unset the resolver.
            if (previousResolver != null) {
                DNSUtil.setDNSResolver(previousResolver);
            }
        }
    }

    private void refusedAddressesAreReported(InetAddress... addresses)
                    throws IOException, InterruptedException {
        // Nothing listens on the port of a socket which is only bound. And as long as it is bound, no one else can use this
        // port of the IPv4 loopback address.
        try (Socket boundSocket = new Socket()) {
            boundSocket.bind(new InetSocketAddress(ipv4Loopback(), 0));
            refusedAddressesAreReported(boundSocket.getLocalPort(), addresses);
        }
    }

    private void refusedAddressesAreReported(int unusedPort, InetAddress... addresses)
                    throws IOException, InterruptedException {
        withAddresses(Arrays.asList(addresses), () -> {
            ModularXmppClientToServerConnection connection = createConnection(unusedPort);
            SmackStateGraphDeadEndException exception = assertThrows(SmackStateGraphDeadEndException.class,
                            connection::connect);

            List<EndpointConnectionException> endpointExceptions = new ArrayList<>();
            for (StateTransitionResult result : exception.getFailedStates().values()) {
                if (result instanceof StateTransitionResult.FailureCausedByException) {
                    endpointExceptions.add(assertInstanceOf(EndpointConnectionException.class,
                                    ((StateTransitionResult.FailureCausedByException<?>) result).getException()));
                }
            }
            assertEquals(1, endpointExceptions.size(), exception.getMessage());

            List<? extends RemoteConnectionException<?>> connectionExceptions = endpointExceptions.get(0).getConnectionExceptions();
            assertEquals(Arrays.asList(addresses), connectionExceptions.stream()
                            .map(e -> e.getAddress().getInetSocketAddress().getAddress()).collect(Collectors.toList()));
            for (RemoteConnectionException<?> connectionException : connectionExceptions) {
                // Must be the actual reason, and not, for example, a ClosedChannelException.
                assertInstanceOf(SocketException.class, connectionException.getException());
            }
            RemoteConnectionException<?> last = connectionExceptions.get(connectionExceptions.size() - 1);
            assertInstanceOf(ConnectException.class, last.getException());
            assertTrue(exception.getMessage().contains(last.getException().toString()), exception.getMessage());

            // The connection state machine listeners are invoked asynchronously.
            List<InetAddress> failedAddresses = new ArrayList<>();
            for (int i = 0; i < addresses.length; i++) {
                TcpHostEvent.ConnectionToHostFailedEvent event = failedEvents.poll(REPLY_TIMEOUT, TimeUnit.MILLISECONDS);
                assertNotNull(event, "Only the failures of " + failedAddresses + " were reported");
                failedAddresses.add(event.getAddress().getInetSocketAddress().getAddress());
            }
            assertEquals(Arrays.asList(addresses), failedAddresses);
        });
    }

    @Test
    public void reasonIsReportedIfOnlyAddressRefuses() throws IOException, InterruptedException {
        refusedAddressesAreReported(ipv4Loopback());
    }

    @Test
    public void reasonsOfAllRefusingAddressesAreReported() throws IOException, InterruptedException {
        refusedAddressesAreReported(ipv6Loopback(), ipv4Loopback());
    }

    @Test
    public void nextAddressIsUsedIfFirstOneRefuses() throws IOException, InterruptedException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, ipv4Loopback())) {
            serverSocket.setSoTimeout(REPLY_TIMEOUT);
            withAddresses(Arrays.asList(ipv6Loopback(), ipv4Loopback()), () -> {
                ModularXmppClientToServerConnection connection = createConnection(serverSocket.getLocalPort());
                Thread connectThread = new Thread(() -> {
                    try {
                        connection.connect();
                    } catch (Exception e) {
                        // Expected, as the server closes the connection.
                    }
                });
                connectThread.start();

                // Fails with a SocketTimeoutException if the client does not try the second address.
                try (Socket socket = serverSocket.accept()) {
                    assertTrue(socket.getInputStream().read() >= 0);
                } finally {
                    connection.instantShutdown();
                    connectThread.join(REPLY_TIMEOUT);
                }
            });
        }
    }
}
