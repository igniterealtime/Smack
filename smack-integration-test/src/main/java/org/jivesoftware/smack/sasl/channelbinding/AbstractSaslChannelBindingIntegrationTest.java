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
package org.jivesoftware.smack.sasl.channelbinding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.ConnectionConfiguration;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.packet.Mechanisms;
import org.jivesoftware.smack.sasl.SASLMechanism;
import org.jivesoftware.smack.sasl.core.ScramPlusMechanism;
import org.jivesoftware.smack.sasl.packet.SaslChannelBindingFeature;

import org.igniterealtime.smack.inttest.AbstractSmackSpecificLowLevelIntegrationTest;
import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.TestNotPossibleException;

/**
 * Performs a login with every mechanism with channel binding which is offered by the server.
 *
 * @param <C> the type of the connection.
 */
abstract class AbstractSaslChannelBindingIntegrationTest<C extends AbstractXMPPConnection>
                extends AbstractSmackSpecificLowLevelIntegrationTest<C> {

    /**
     * The offered mechanisms with channel binding that are supported by Smack.
     */
    private final List<String> mechanisms = new ArrayList<>();

    AbstractSaslChannelBindingIntegrationTest(SmackIntegrationTestEnvironment environment, Class<C> connectionClass)
                    throws Exception {
        super(environment, connectionClass);

        C connection = getSpecificUnconnectedConnection();
        try {
            connection.connect();
            if (!connection.isSecureConnection()) {
                throw new TestNotPossibleException("TLS is not used");
            }

            SaslChannelBindingFeature feature = connection.getFeature(SaslChannelBindingFeature.class);
            if (feature == null) {
                throw new TestNotPossibleException("XEP-0440 is not supported by service");
            }
            boolean usableTypeAnnounced = feature.getChannelBindingTypes().contains(SaslChannelBindingFeature.TLS_SERVER_END_POINT)
                            || (TlsKeyingMaterial.isExporterAvailable()
                            && feature.getChannelBindingTypes().contains(SaslChannelBindingFeature.TLS_EXPORTER));
            if (!usableTypeAnnounced) {
                throw new TestNotPossibleException("Smack supports none of the channel binding types announced by service: "
                                + feature.getChannelBindingTypes());
            }

            Mechanisms offeredMechanisms = connection.getFeature(Mechanisms.class);
            for (SASLMechanism mechanism : SASLAuthentication.getRegisteredSASLMechanisms()) {
                if (mechanism instanceof ScramPlusMechanism && offeredMechanisms != null
                                && offeredMechanisms.getMechanisms().contains(mechanism.getName())) {
                    mechanisms.add(mechanism.getName());
                }
            }
            if (mechanisms.isEmpty()) {
                throw new TestNotPossibleException("Service offers no SASL mechanism with channel binding");
            }
        } finally {
            connection.disconnect();
        }
    }

    final void loginWithEveryMechanism(ConfigurationApplier configurationApplier) throws Exception {
        for (String mechanism : mechanisms) {
            // The mechanisms are blacklisted if Smack can not use 'tls-exporter' on the current platform.
            final boolean wasBlacklisted = SASLAuthentication.unBlacklistSASLMechanism(mechanism);
            try {
                login(mechanism, configurationApplier);
            } finally {
                if (wasBlacklisted) {
                    SASLAuthentication.blacklistSASLMechanism(mechanism);
                }
            }
        }
    }

    private void login(String mechanism, ConfigurationApplier configurationApplier) throws Exception {
        C connection = getSpecificUnconnectedConnection(builder -> {
            configurationApplier.applyTo(builder);
            builder.addEnabledSaslMechanism(Collections.singletonList(mechanism));
        });
        // The second time, the TLS session may be resumed.
        for (int i = 1; i <= 2; i++) {
            try {
                connection.connect();
                connection.login();
                assertTrue(connection.isAuthenticated(), "Expected to be authenticated using " + mechanism + " on login #" + i);
                assertEquals(mechanism, getUsedMechanism(connection), "Unexpected mechanism on login #" + i);
            } finally {
                connection.disconnect();
            }
        }
    }

    /**
     * Get the name of the mechanism the given connection used to authenticate.
     *
     * @param connection the connection.
     * @return the name of the mechanism.
     */
    String getUsedMechanism(C connection) {
        return connection.getUsedSaslMechansism();
    }

    interface ConfigurationApplier {
        void applyTo(ConnectionConfiguration.Builder<?, ?> builder);
    }
}
