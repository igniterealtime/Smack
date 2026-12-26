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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.tcp.ChannelBindingTestServer.ClientKind;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests logins with the channel binding type 'tls-server-end-point' via TLS, and without channel binding. The tests for
 * 'tls-exporter' are part of smack-java25.
 */
public class ChannelBindingLoginTest extends SmackTestSuite {

    private static final String MECHANISM = "SCRAM-SHA-256-PLUS";

    private boolean removedFromBlacklist;

    @BeforeEach
    public void enableChannelBinding() {
        removedFromBlacklist = SASLAuthentication.unBlacklistSASLMechanism(MECHANISM);
    }

    @AfterEach
    public void restoreBlacklist() {
        if (removedFromBlacklist) {
            SASLAuthentication.blacklistSASLMechanism(MECHANISM);
        }
    }

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void tlsServerEndPoint(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer("SHA256withECDSA", "SHA-256")) {
            server.setChannelBindingTypes("tls-exporter", "tls-server-end-point");
            login(server, clientKind);
            assertEquals(Collections.singletonList("SCRAM-SHA-256-PLUS p=tls-server-end-point"), server.getAttempts());
        }
    }

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void tlsServerEndPointUsesHashOfCertificate(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer("SHA384withECDSA", "SHA-384")) {
            server.setChannelBindingTypes("tls-server-end-point");
            login(server, clientKind);
            assertEquals(Collections.singletonList("SCRAM-SHA-256-PLUS p=tls-server-end-point"), server.getAttempts());
        }
    }

    /**
     * An attacker which is trusted by the client, but which has another certificate than the server.
     *
     * @param clientKind the kind of the client.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void loginFailsIfServerHasOtherCertificate(ClientKind clientKind) throws Exception {
        final byte[] hashOfOtherCertificate = new byte[32];
        try (ChannelBindingTestServer server = new ChannelBindingTestServer(ServerSslContext.create(),
                        sslSocket -> hashOfOtherCertificate, null)) {
            server.setChannelBindingTypes("tls-server-end-point");
            AbstractXMPPConnection connection = server.createClient(clientKind);
            connection.connect();
            assertThrows(SASLErrorException.class, () -> connection.login());
            connection.disconnect();
            assertEquals(Collections.singletonList("SCRAM-SHA-256-PLUS p=tls-server-end-point"), server.getAttempts());
        }
    }

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void serverWithoutChannelBinding(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer("SHA256withECDSA", "SHA-256")) {
            server.setMechanisms("SCRAM-SHA-256", "PLAIN");
            login(server, clientKind);
            assertEquals(Collections.singletonList("SCRAM-SHA-256 y"), server.getAttempts());
        }
    }

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void channelBindingIsNotUsedIfBlacklisted(ClientKind clientKind) throws Exception {
        SASLAuthentication.blacklistSASLMechanism(MECHANISM);
        try (ChannelBindingTestServer server = createServer("SHA256withECDSA", "SHA-256")) {
            // Not usable by Smack.
            server.setChannelBindingTypes("tls-unique");
            login(server, clientKind);
            assertEquals(Collections.singletonList("SCRAM-SHA-256 n"), server.getAttempts());
        }
    }

    /**
     * If the authentication is aborted, then nothing must be sent, and there must be no fall back to another mechanism,
     * nor from SASL2 to SASL.
     *
     * @param clientKind the kind of the client.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void nothingIsSentIfAborted(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer("SHA256withECDSA", "SHA-256")) {
            // No channel binding types.
            assertAborts(server, clientKind);

            // No common channel binding type.
            server.setChannelBindingTypes("tls-unique");
            assertAborts(server, clientKind);

            // No mechanism with channel binding.
            server.setMechanisms("SCRAM-SHA-256", "PLAIN");
            server.setChannelBindingTypes("tls-server-end-point");
            assertAborts(server, clientKind);
        }
    }

    private static void assertAborts(ChannelBindingTestServer server, ClientKind clientKind) throws Exception {
        AbstractXMPPConnection connection = server.createClient(clientKind);
        connection.connect();
        for (int i = 0; i < 2; i++) {
            SmackSaslException exception = assertThrows(SmackSaslException.class, () -> connection.login());
            assertTrue(exception.getMessage().contains("XEP-0440"), exception.getMessage());
            assertFalse(connection.isAuthenticated());
        }
        connection.disconnect();
        assertEquals(Collections.emptyList(), server.getAttempts());
        assertEquals(Collections.emptyList(), server.getFailures());
    }

    private static ChannelBindingTestServer createServer(String signatureAlgorithm, String hashAlgorithm)
                    throws Exception {
        return new ChannelBindingTestServer(ServerSslContext.create("EC", signatureAlgorithm),
                        ChannelBindingTestServer.hashOfCertificate(hashAlgorithm), null);
    }

    private static void login(ChannelBindingTestServer server, ClientKind clientKind) throws Exception {
        AbstractXMPPConnection connection = server.createClient(clientKind);
        connection.connect();
        connection.login();
        assertTrue(connection.isAuthenticated());
        connection.disconnect();
        assertEquals(Collections.emptyList(), server.getFailures());
    }
}
