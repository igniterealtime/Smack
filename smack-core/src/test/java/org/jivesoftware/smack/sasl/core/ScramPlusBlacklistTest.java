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
package org.jivesoftware.smack.sasl.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Proxy;
import java.util.stream.Stream;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.DummyConnection;
import org.jivesoftware.smack.DummyConnection.DummyConnectionConfiguration;
import org.jivesoftware.smack.sasl.packet.SaslNonza.AuthMechanism;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.stringencoder.Base64;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jxmpp.jid.JidTestUtil;

/**
 * The SCRAM mechanisms with channel binding are blacklisted, as servers may announce them without supporting the only
 * channel binding type we support.
 */
public class ScramPlusBlacklistTest extends SmackTestSuite {

    static Stream<ScramMechanism> mechanisms() {
        return Stream.of(new SCRAMSHA1Mechanism(), new ScramSha256Mechanism(), new ScramSha512Mechanism());
    }

    @ParameterizedTest
    @MethodSource("mechanisms")
    public void plusVariantIsNotEnabledPerDefault(ScramMechanism mechanism) {
        DummyConnectionConfiguration configuration = DummyConnection.getDummyConfigurationBuilder().build();
        assertFalse(configuration.isEnabledSaslMechanism(mechanism.getName() + "-PLUS"));
    }

    /**
     * If we would send the GS2 flag 'y', then a server which announced the '-PLUS' variant has to assume a downgrade
     * attack, and fails the authentication.
     *
     * @param mechanism the mechanism without channel binding.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @MethodSource("mechanisms")
    public void channelBindingIsNotClaimedToBeSupported(ScramMechanism mechanism) throws Exception {
        DummyConnectionConfiguration configuration = DummyConnection.getDummyConfigurationBuilder().build();
        DummyConnection connection = new DummyConnection(configuration);
        SSLSession sslSession = (SSLSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] { SSLSession.class }, (proxy, method, args) -> null);

        mechanism.instanceForAuthentication(connection, configuration)
                        .authenticate("user", "unused", JidTestUtil.DOMAIN_BARE_JID_1, "pencil", null, sslSession);

        AuthMechanism authMechanism = connection.getSentPacket();
        String clientFirstMessage = Base64.decodeToString(authMechanism.getAuthenticationText());
        assertEquals("n,,", clientFirstMessage.substring(0, 3));
    }
}
