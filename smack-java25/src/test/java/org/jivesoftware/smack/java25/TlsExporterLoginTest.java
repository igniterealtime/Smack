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
package org.jivesoftware.smack.java25;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.tcp.ChannelBindingTestServer;
import org.jivesoftware.smack.tcp.ChannelBindingTestServer.ClientKind;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests logins with the channel binding type 'tls-exporter' via TLS.
 */
public class TlsExporterLoginTest extends SmackTestSuite {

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

    /**
     * The configuration of Prosody 13, with TLS 1.3, if it is not changed.
     *
     * @param clientKind the kind of the client.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void serverWithOnlyTlsExporter(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer()) {
            server.setChannelBindingTypes("tls-exporter");
            AbstractXMPPConnection connection = server.createClient(clientKind);
            // The TLS sessions of the later connections are resumed, but their keying material is a different one.
            for (int i = 0; i < 3; i++) {
                assertLogin(server, connection, "tls-exporter");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void tlsExporterIsPreferred(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer()) {
            server.setChannelBindingTypes("tls-server-end-point", "tls-exporter");
            assertLogin(server, server.createClient(clientKind), "tls-exporter");
        }
    }

    /**
     * After a login failed, another one requires a new TLS connection (RFC 9266 § 4.1).
     *
     * @param clientKind the kind of the client.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(ClientKind.class)
    public void loginAfterWrongPasswordRequiresReconnect(ClientKind clientKind) throws Exception {
        try (ChannelBindingTestServer server = createServer()) {
            server.setChannelBindingTypes("tls-server-end-point", "tls-exporter");
            AbstractXMPPConnection connection = server.createClient(clientKind);
            connection.connect();
            assertThrows(SASLErrorException.class,
                            () -> connection.login(ChannelBindingTestServer.USERNAME, "wrong"));
            assertEquals(Collections.singletonList(MECHANISM + " p=tls-exporter"), server.getAttempts());

            // Now with the right password.
            SmackSaslException exception = assertThrows(SmackSaslException.class,
                            () -> connection.login(ChannelBindingTestServer.USERNAME, ChannelBindingTestServer.PASSWORD));
            assertTrue(exception.getMessage().contains("Disconnect and connect"), exception.getMessage());
            assertEquals(Collections.emptyList(), server.getAttempts());
            connection.disconnect();

            // This uses the credentials of the previous login.
            assertLogin(server, connection, "tls-exporter");
        }
    }

    private static ChannelBindingTestServer createServer() throws Exception {
        return new ChannelBindingTestServer(ServerSslContext.create(),
                        ChannelBindingTestServer.hashOfCertificate("SHA-256"),
                        sslSocket -> TlsKeyingMaterial.export(sslSocket, "EXPORTER-Channel-Binding", new byte[0], 32));
    }

    private static void assertLogin(ChannelBindingTestServer server, AbstractXMPPConnection connection,
                    String channelBindingType) throws Exception {
        connection.connect();
        connection.login();
        assertTrue(connection.isAuthenticated());
        connection.disconnect();
        assertEquals(Collections.singletonList(MECHANISM + " p=" + channelBindingType), server.getAttempts());
        assertEquals(Collections.emptyList(), server.getFailures());
    }
}
