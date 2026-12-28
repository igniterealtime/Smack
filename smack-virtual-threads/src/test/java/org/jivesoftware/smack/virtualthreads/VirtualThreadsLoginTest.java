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
package org.jivesoftware.smack.virtualthreads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.tcp.ChannelBindingTestServer;
import org.jivesoftware.smack.tcp.ChannelBindingTestServer.ClientKind;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests logins via TLS while virtual threads are used.
 */
public class VirtualThreadsLoginTest extends SmackTestSuite {

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    @Timeout(60)
    public void login(ClientKind clientKind)
                    throws SmackException, XMPPException, IOException, InterruptedException, GeneralSecurityException {
        try (ChannelBindingTestServer server = new ChannelBindingTestServer(ServerSslContext.create(),
                        ChannelBindingTestServer.hashOfCertificate("SHA-256"), sslSocket -> new byte[0])) {
            server.setMechanisms("SCRAM-SHA-256");
            AbstractXMPPConnection connection = server.createClient(clientKind);
            for (int i = 0; i < 3; i++) {
                connection.connect();
                connection.login();
                assertTrue(connection.isAuthenticated());

                if (clientKind == ClientKind.LEGACY) {
                    // There are no platform threads if those are virtual threads.
                    int expectedPlatformThreads = VirtualThreadFactoryTest.VIRTUAL_THREADS_EXPECTED ? 0 : 2;
                    assertEquals(expectedPlatformThreads, getPlatformThreadsOf(connection).size());
                }

                connection.disconnect();
            }
            assertEquals(Collections.emptyList(), server.getFailures());
        }
    }

    /**
     * Get the platform threads which read from and write to the socket of the given connection.
     *
     * @param connection the connection.
     * @return the names of the threads.
     */
    private static Set<String> getPlatformThreadsOf(AbstractXMPPConnection connection) {
        String suffix = " (" + connection.getConnectionCounter() + ")";
        return Thread.getAllStackTraces().keySet().stream()
                        .map(Thread::getName)
                        .filter(name -> name.equals("Smack Reader" + suffix) || name.equals("Smack Writer" + suffix))
                        .collect(Collectors.toSet());
    }
}
