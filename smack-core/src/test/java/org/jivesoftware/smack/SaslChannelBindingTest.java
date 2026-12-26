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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.DummyConnection.DummyConnectionConfiguration;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha1PlusMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha256PlusMechanism;
import org.jivesoftware.smack.sasl.core.ScramSha512PlusMechanism;
import org.jivesoftware.smack.sasl.packet.SaslChannelBindingFeature;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.ByteUtils;
import org.jivesoftware.smack.util.TLSUtils;
import org.jivesoftware.smack.util.TlsTestUtil;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests the negotiation of channel binding, see XEP-0440: SASL Channel-Binding Type Capability.
 */
public class SaslChannelBindingTest extends SmackTestSuite {

    private static final String[] PLUS_MECHANISMS = {
        ScramSha1PlusMechanism.NAME, ScramSha256PlusMechanism.NAME, ScramSha512PlusMechanism.NAME,
    };

    private static final String BOTH = "tls-server-end-point,tls-exporter";

    private static final SSLSession TLS_1_3 = TlsTestUtil.createSslSession(TLSUtils.PROTO_TLSV1_3,
                    TlsTestUtil.createCertificate("SHA256withRSA"));

    private static final SSLSession TLS_1_2 = TlsTestUtil.createSslSession(TLSUtils.PROTO_TLSV1_2,
                    TlsTestUtil.createCertificate("SHA256withRSA"));

    private static final SSLSession TLS_1_3_ED25519 = TlsTestUtil.createSslSession(TLSUtils.PROTO_TLSV1_3,
                    TlsTestUtil.createCertificate("Ed25519"));

    private final List<String> removedFromBlacklist = new ArrayList<>();

    private TestConnection connection = new TestConnection("exported-1");

    @BeforeEach
    public void enableChannelBinding() {
        // Those are blacklisted if TLS keying material can not be exported, as it is the case in this test.
        for (String mechanism : PLUS_MECHANISMS) {
            if (SASLAuthentication.unBlacklistSASLMechanism(mechanism)) {
                removedFromBlacklist.add(mechanism);
            }
        }
    }

    @AfterEach
    public void restoreBlacklist() {
        removedFromBlacklist.forEach(SASLAuthentication::blacklistSASLMechanism);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        // The strongest usable type is selected.
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1             | tls-server-end-point,tls-exporter | SCRAM-SHA-1-PLUS   | p=tls-exporter",
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1             | tls-exporter                      | SCRAM-SHA-1-PLUS   | p=tls-exporter",
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1             | tls-server-end-point              | SCRAM-SHA-1-PLUS   | p=tls-server-end-point",
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1             | tls-unique,tls-server-end-point   | SCRAM-SHA-1-PLUS   | p=tls-server-end-point",
        "SCRAM-SHA-256-PLUS,SCRAM-SHA-256         | tls-exporter                      | SCRAM-SHA-256-PLUS | p=tls-exporter",
        // The strongest mechanism with channel binding is selected.
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-256-PLUS,SCRAM-SHA-512-PLUS,SCRAM-SHA-512 | tls-exporter | SCRAM-SHA-512-PLUS | p=tls-exporter",
        // Channel binding is preferred over a stronger hash function.
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-512,PLAIN     | tls-exporter                      | SCRAM-SHA-1-PLUS   | p=tls-exporter",
        // The server appears to not support channel binding.
        "SCRAM-SHA-1,SCRAM-SHA-256                |                                   | SCRAM-SHA-256      | y",
    })
    public void selectsMechanismAndType(String mechanisms, String types, String expectedMechanism, String expectedFlag)
                    throws Exception {
        connection.announce(types);
        SASLMechanism mechanism = select(mechanisms, TLS_1_3);
        assertEquals(expectedMechanism, mechanism.getName());
        assertEquals(expectedFlag, authenticate(mechanism, TLS_1_3));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        // Mechanisms with channel binding, but no channel binding types.
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1,PLAIN |                          | does not announce the channel binding types",
        // Channel binding types, but no mechanism with channel binding.
        "SCRAM-SHA-1,PLAIN                  | tls-exporter             | offers no mechanism with channel binding",
        "SCRAM-SHA-1,PLAIN                  | unknown                  | offers no mechanism with channel binding",
        "PLAIN                              | tls-server-end-point     | offers no mechanism with channel binding",
        // No common channel binding type.
        "SCRAM-SHA-1-PLUS,SCRAM-SHA-1,PLAIN | tls-unique,unknown       | None of the channel binding types",
        // No common mechanism with channel binding.
        "SCRAM-SHA3-512-PLUS,SCRAM-SHA-1    | tls-exporter             | but only the following ones are enabled",
    })
    public void aborts(String mechanisms, String types, String expectedMessage) {
        connection.announce(types);
        SmackSaslException exception = assertThrows(SmackSaslException.class, () -> select(mechanisms, TLS_1_3));
        assertTrue(exception.getMessage().contains(expectedMessage), exception.getMessage());
    }

    @Test
    public void announcementWithoutTypesIsNoAnnouncement() throws Exception {
        connection.enableStreamFeature(new SaslChannelBindingFeature(new ArrayList<>()));
        assertEquals("y", authenticate(select("SCRAM-SHA-1", TLS_1_3), TLS_1_3));
        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3));
    }

    @Test
    public void tlsExporterRequiresTls13() throws Exception {
        connection.announce(BOTH);
        assertEquals("p=tls-server-end-point",
                        authenticate(select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_2), TLS_1_2));

        connection = new TestConnection("exported-1");
        connection.announce("tls-exporter");
        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_2));
    }

    @Test
    public void tlsExporterRequiresExporter() throws Exception {
        connection = new TestConnection(null);
        connection.announce(BOTH);
        assertEquals("p=tls-server-end-point",
                        authenticate(select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3), TLS_1_3));

        connection = new TestConnection(null);
        connection.announce("tls-exporter");
        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3));
    }

    @Test
    public void tlsServerEndPointRequiresSuitableCertificate() throws Exception {
        connection.announce(BOTH);
        assertEquals("p=tls-exporter",
                        authenticate(select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3_ED25519), TLS_1_3_ED25519));

        connection = new TestConnection("exported-1");
        connection.announce("tls-server-end-point");
        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3_ED25519));
    }

    /**
     * There is no access to the TLS session if WebSocket or BOSH is used.
     *
     * @param types the announced channel binding types.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = { "", BOTH, "tls-unique" })
    public void noChannelBindingWithoutTlsSession(String types) throws Exception {
        connection.announce(types);
        SASLMechanism mechanism = select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", null);
        assertEquals("SCRAM-SHA-1", mechanism.getName());
        assertEquals("n", authenticate(mechanism, null));

        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS", null));
    }

    @ParameterizedTest
    @ValueSource(strings = { "", BOTH, "tls-unique" })
    public void noChannelBindingIfDisabled(String types) throws Exception {
        connection = new TestConnection("exported-1", "SCRAM-SHA-1", "PLAIN");
        connection.announce(types);
        SASLMechanism mechanism = select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3);
        assertEquals("SCRAM-SHA-1", mechanism.getName());
        assertEquals("n", authenticate(mechanism, TLS_1_3));
    }

    @ParameterizedTest
    @ValueSource(strings = { "", BOTH, "tls-unique" })
    public void noChannelBindingIfBlacklisted(String types) throws Exception {
        for (String mechanism : PLUS_MECHANISMS) {
            SASLAuthentication.blacklistSASLMechanism(mechanism);
        }
        removedFromBlacklist.clear();

        connection.announce(types);
        SASLMechanism mechanism = select("SCRAM-SHA-1-PLUS,SCRAM-SHA-1", TLS_1_3);
        assertEquals("SCRAM-SHA-1", mechanism.getName());
        assertEquals("n", authenticate(mechanism, TLS_1_3));
    }

    /**
     * Mechanisms which do not use a password must stay usable, for example ones which use a client certificate.
     *
     * @param types the announced channel binding types.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(strings = { "", BOTH, "tls-unique" })
    public void noChannelBindingWithoutPassword(String types) throws Exception {
        connection.announce(types);
        SASLMechanism mechanism = SASLAuthentication.selectMechanism(null, null,
                        Arrays.asList("SCRAM-SHA-1-PLUS", "SCRAM-SHA-1", "ANONYMOUS"), connection,
                        connection.getConfiguration(), TLS_1_3, null);
        assertEquals("ANONYMOUS", mechanism.getName());
    }

    /**
     * If channel binding can be used, then there must be no fall back to a mechanism which does not use it.
     */
    @Test
    public void noFallbackIfChannelBindingMechanismIsSkipped() {
        connection.announce(BOTH);
        Function<SASLMechanism, String> skipPlus = m -> m.getName().endsWith("-PLUS") ? "test" : null;
        SmackSaslException exception = assertThrows(SmackSaslException.class, () -> SASLAuthentication.selectMechanism(
                        null, "pencil", Arrays.asList("SCRAM-SHA-1-PLUS", "SCRAM-SHA-1", "X-OAUTH2"), connection,
                        connection.getConfiguration(), TLS_1_3, skipPlus));
        assertTrue(exception.getMessage().contains("Skipping SCRAM-SHA-1 because the server also offers mechanisms with"
                        + " channel binding"), exception.getMessage());
    }

    /**
     * RFC 9266 § 4.1: The channel binding must not be used for more than one authentication mechanism instance on a given
     * TLS connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void tlsExporterIsUsedOncePerTlsConnection() throws Exception {
        connection.announce(BOTH);
        assertEquals("p=tls-exporter", authenticate(select("SCRAM-SHA-1-PLUS", TLS_1_3), TLS_1_3));

        SmackSaslException exception = assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS", TLS_1_3));
        assertTrue(exception.getMessage().contains("Disconnect and connect"), exception.getMessage());

        // The next TLS connection, which has other keying material.
        connection.keyingMaterial = "exported-2";
        assertEquals("p=tls-exporter", authenticate(select("SCRAM-SHA-1-PLUS", TLS_1_3), TLS_1_3));
        assertThrows(SmackSaslException.class, () -> select("SCRAM-SHA-1-PLUS", TLS_1_3));
    }

    /**
     * If a mechanism without channel binding is selected, for example one of FAST, then 'tls-exporter' was not used.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void tlsExporterIsNotUsedByOtherMechanisms() throws Exception {
        connection.announce(BOTH);
        for (int i = 0; i < 2; i++) {
            SASLMechanism mechanism = SASLAuthentication.selectMechanism(null, "pencil",
                            Arrays.asList("SCRAM-SHA-1-PLUS", "HT-SHA-256-NONE"), connection,
                            connection.getConfiguration(), TLS_1_3, null);
            assertEquals("HT-SHA-256-NONE", mechanism.getName());
        }
        assertEquals("p=tls-exporter", authenticate(select("SCRAM-SHA-1-PLUS", TLS_1_3), TLS_1_3));
    }

    @Test
    public void tlsServerEndPointCanBeUsedAgain() throws Exception {
        connection.announce("tls-server-end-point");
        for (int i = 0; i < 2; i++) {
            assertEquals("p=tls-server-end-point", authenticate(select("SCRAM-SHA-1-PLUS", TLS_1_3), TLS_1_3));
        }
    }

    private SASLMechanism select(String mechanisms, SSLSession sslSession) throws SmackSaslException {
        return SASLAuthentication.selectMechanism(null, "pencil", Arrays.asList(mechanisms.split(",")), connection,
                        connection.getConfiguration(), sslSession, null);
    }

    /**
     * Perform the authentication up to the client-final-message and verify the channel binding data it contains.
     *
     * @param mechanism the SCRAM mechanism.
     * @param sslSession the TLS session.
     * @return the GS2 channel binding flag sent by the client.
     * @throws Exception if an exception occurs.
     */
    private String authenticate(SASLMechanism mechanism, SSLSession sslSession) throws Exception {
        String clientFirstMessage = new String(mechanism.getInitialResponse("user", "unused",
                        JidTestUtil.DOMAIN_BARE_JID_1, "pencil", null, sslSession), StandardCharsets.UTF_8);
        String gs2Header = clientFirstMessage.substring(0, clientFirstMessage.indexOf("n=user"));
        String nonce = clientFirstMessage.substring(clientFirstMessage.indexOf(",r=") + 3);
        String serverFirstMessage = "r=" + nonce + "server,s=QSXCR+Q6sek8bf92,i=1";
        String clientFinalMessage = new String(mechanism.evaluateChallengeBytes(
                        serverFirstMessage.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);

        String flag = gs2Header.substring(0, gs2Header.indexOf(','));
        byte[] expectedData = new byte[0];
        if (flag.equals("p=tls-exporter")) {
            expectedData = connection.keyingMaterial.getBytes(StandardCharsets.UTF_8);
        } else if (flag.equals("p=tls-server-end-point")) {
            expectedData = TLSUtils.getChannelBindingTlsServerEndPoint(sslSession);
        }
        String channelBinding = clientFinalMessage.substring("c=".length(), clientFinalMessage.indexOf(",r="));
        assertArrayEquals(ByteUtils.concat(gs2Header.getBytes(StandardCharsets.UTF_8), expectedData),
                        Base64.decode(channelBinding));
        return flag;
    }

    private static final class TestConnection extends DummyConnection {

        private String keyingMaterial;

        private TestConnection(String keyingMaterial, String... enabledMechanisms) {
            super(configuration(enabledMechanisms));
            this.keyingMaterial = keyingMaterial;
        }

        private static DummyConnectionConfiguration configuration(String... enabledMechanisms) {
            DummyConnectionConfiguration.Builder builder = getDummyConfigurationBuilder();
            for (String mechanism : enabledMechanisms) {
                if (SASLAuthentication.isSaslMechanismRegistered(mechanism)) {
                    builder.addEnabledSaslMechanism(mechanism);
                }
            }
            return builder.build();
        }

        private void announce(String types) {
            if (types != null && !types.isEmpty()) {
                enableStreamFeature(new SaslChannelBindingFeature(Arrays.asList(types.split(","))));
            }
        }

        @Override
        protected byte[] exportTlsKeyingMaterial(String label, byte[] context, int length) {
            // RFC 9266 § 2
            assertEquals("EXPORTER-Channel-Binding", label);
            assertArrayEquals(new byte[0], context);
            assertEquals(32, length);
            return keyingMaterial == null ? null : keyingMaterial.getBytes(StandardCharsets.UTF_8);
        }
    }
}
