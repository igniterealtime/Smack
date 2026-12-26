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

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.packet.SaslChannelBindingFeature;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jxmpp.jid.JidTestUtil;

/**
 * Tests the case where there is an exporter, but where it can not export the keying material of the connection, because
 * the application uses a TLS implementation other than the one of the platform.
 */
public class TlsImplementationWithoutExporterTest extends SmackTestSuite {

    private static final String MECHANISM = "SCRAM-SHA-256-PLUS";

    /**
     * {@link DummyConnection} does not export keying material.
     */
    private final DummyConnection connection = new DummyConnection();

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

    @Test
    public void channelBindingIsNotUsed() throws Exception {
        assertTrue(TlsKeyingMaterial.isExporterAvailable());
        SASLMechanism mechanism = select("TLSv1.3", "tls-exporter");
        assertEquals("SCRAM-SHA-256", mechanism.getName());
        String clientFirstMessage = new String(mechanism.getInitialResponse("user", "unused",
                        JidTestUtil.DOMAIN_BARE_JID_1, "pencil", null, null), StandardCharsets.UTF_8);
        assertTrue(clientFirstMessage.startsWith("n,,"), clientFirstMessage);
    }

    @Test
    public void abortsIfThereIsAnotherReason() {
        assertThrows(SmackSaslException.class, () -> select("TLSv1.2", "tls-exporter"));
        assertThrows(SmackSaslException.class, () -> select("TLSv1.3", "tls-unique"));
    }

    private SASLMechanism select(String protocol, String channelBindingType) throws SmackSaslException {
        connection.enableStreamFeature(new SaslChannelBindingFeature(Arrays.asList(channelBindingType)));
        SSLSession sslSession = (SSLSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] { SSLSession.class }, (proxy, method, args) -> switch (method.getName()) {
                        case "getProtocol" -> protocol;
                        case "getPeerCertificates" -> throw new SSLPeerUnverifiedException("No certificate");
                        default -> throw new UnsupportedOperationException(method.toString());
                        });
        return SASLAuthentication.selectMechanism(null, "pencil", Arrays.asList(MECHANISM, "SCRAM-SHA-256"), connection,
                        connection.getConfiguration(), sslSession, null);
    }
}
