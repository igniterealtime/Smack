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
package org.jivesoftware.smack.fast;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.bind2.Bind2Module;
import org.jivesoftware.smack.bind2.Bind2ModuleDescriptor;
import org.jivesoftware.smack.bind2.element.Bind2Elements;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.fast.element.FastElements;
import org.jivesoftware.smack.sasl.ht.SaslHtMechanism;
import org.jivesoftware.smack.sasl.packet.Sasl2Feature;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Module;
import org.jivesoftware.smack.sasl.sasl2.Sasl2ModuleDescriptor;

import org.igniterealtime.smack.inttest.AbstractSmackSpecificLowLevelIntegrationTest;
import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.TestNotPossibleException;
import org.igniterealtime.smack.inttest.annotations.SmackIntegrationTest;
import org.igniterealtime.smack.inttest.annotations.SpecificationReference;

@SpecificationReference(document = "XEP-0484", version = "0.2.0")
public class FastIntegrationTest extends AbstractSmackSpecificLowLevelIntegrationTest<ModularXmppClientToServerConnection> {

    @SuppressWarnings("this-escape")
    public FastIntegrationTest(SmackIntegrationTestEnvironment environment) throws Exception {
        super(environment, ModularXmppClientToServerConnection.class);
        ModularXmppClientToServerConnection connection = getSpecificUnconnectedConnection();
        try {
            connection.connect();
            Sasl2Feature sasl2Feature = connection.getFeature(Sasl2Feature.class);
            if (sasl2Feature == null || !sasl2Feature.hasInlineFeature(FastElements.Fast.class)) {
                throw new TestNotPossibleException("XEP-0484: FAST not supported by service");
            }
        } finally {
            connection.disconnect();
        }
    }

    @SmackIntegrationTest
    public void testFastTokenRequestAndSubsequentAuthentication() throws Exception {
        ModularXmppClientToServerConnection testConn1 = getSpecificUnconnectedConnection(builder -> {
            ModularXmppClientToServerConnectionConfiguration.Builder modularBuilder =
                (ModularXmppClientToServerConnectionConfiguration.Builder) builder;
            modularBuilder.with(FastModuleDescriptor.Builder.class)
                .setPreferredFastMechanism("HT-SHA-256-NONE")
                .setAutoRequestToken(true)
                .buildModule();
            enableIfNotBlacklisted(modularBuilder, "SCRAM-SHA-256-PLUS");
            modularBuilder.addEnabledSaslMechanism("SCRAM-SHA-256");
            modularBuilder.addEnabledSaslMechanism("HT-SHA-256-NONE");
            modularBuilder.addEnabledSaslMechanism("HT-SHA-256-ENDP");
        });

        FastToken token;
        try {
            testConn1.connect();
            testConn1.login();

            assertTrue(testConn1.isAuthenticated(), "Connection 1 should be authenticated");
            FastModule fastModule1 = testConn1.getConnectionModuleFor(FastModuleDescriptor.class);
            assertNotNull(fastModule1);
            token = fastModule1.getFastToken();
            assertNotNull(token, "FAST token should have been received and stored");
        } finally {
            testConn1.disconnect();
        }

        // Reconnect testConn1 using the stored FAST token for fast re-authentication
        try {
            testConn1.connect();
            boolean bind2Supported = testConn1.getFeature(Sasl2Feature.class).hasInlineFeature(Bind2Elements.Bind.class);
            testConn1.login();

            assertTrue(testConn1.isAuthenticated(), "Connection should be authenticated using FAST");
            Sasl2Module sasl2Module = testConn1.getConnectionModuleFor(Sasl2ModuleDescriptor.class);
            assertNotNull(sasl2Module);
            assertNotNull(sasl2Module.getSasl2AuthenticationResult());
            assertTrue(sasl2Module.getSasl2AuthenticationResult().getUsedSaslMechanism() instanceof SaslHtMechanism,
                    "Expected FAST authentication to use SaslHtMechanism");

            if (bind2Supported) {
                Bind2Module bind2Module = testConn1.getConnectionModuleFor(Bind2ModuleDescriptor.class);
                assertNotNull(bind2Module.getBind2SuccessResult(), "Expected Bind2 to be used together with FAST");
            }
        } finally {
            testConn1.disconnect();
        }
    }

    @SmackIntegrationTest
    public void testFastWithoutBind2() throws Exception {
        ModularXmppClientToServerConnection testConn = getSpecificUnconnectedConnection(builder -> {
            ModularXmppClientToServerConnectionConfiguration.Builder modularBuilder =
                (ModularXmppClientToServerConnectionConfiguration.Builder) builder;
            modularBuilder.removeModule(Bind2ModuleDescriptor.class);
            modularBuilder.with(FastModuleDescriptor.Builder.class)
                .setAutoRequestToken(true)
                .buildModule();
        });

        try {
            testConn.connect();
            testConn.login();

            assertTrue(testConn.isAuthenticated(), "Connection should be authenticated");
            FastModule fastModule = testConn.getConnectionModuleFor(FastModuleDescriptor.class);
            assertNotNull(fastModule.getFastToken(), "FAST token should have been received without Bind2");
        } finally {
            testConn.disconnect();
        }

        try {
            testConn.connect();
            testConn.login();

            assertTrue(testConn.isAuthenticated(), "Connection should be authenticated using FAST");
            assertNotNull(testConn.getUser().getResourcepart(), "Expected a resource to be bound");
            Sasl2Module sasl2Module = testConn.getConnectionModuleFor(Sasl2ModuleDescriptor.class);
            assertTrue(sasl2Module.getSasl2AuthenticationResult().getUsedSaslMechanism() instanceof SaslHtMechanism,
                    "Expected FAST authentication to use SaslHtMechanism");
        } finally {
            testConn.disconnect();
        }
    }

    @SmackIntegrationTest
    public void testInvalidFastTokenDegradesGracefully() throws Exception {
        final String fastMechanism = "HT-SHA-256-NONE";
        // Counts how often the module discarded the token because the service rejected it.
        AtomicInteger invalidatedTokens = new AtomicInteger();
        FastTokenListener fastTokenListener = new FastTokenListener() {
            @Override
            public void onFastTokenReceived(FastToken token) {
            }

            @Override
            public void onFastTokenInvalidated() {
                invalidatedTokens.incrementAndGet();
            }
        };
        ModularXmppClientToServerConnection testConn = getSpecificUnconnectedConnection(builder -> {
            ModularXmppClientToServerConnectionConfiguration.Builder modularBuilder =
                (ModularXmppClientToServerConnectionConfiguration.Builder) builder;
            modularBuilder.with(FastModuleDescriptor.Builder.class)
                .setFastToken(new FastToken("invalid-fast-token-xyz", fastMechanism))
                .addFastTokenListener(fastTokenListener)
                .setAutoRequestToken(true)
                .buildModule();
        });

        try {
            testConn.connect();
            if (!testConn.getFeature(Sasl2Feature.class).isMechanismAvailable(fastMechanism)) {
                throw new TestNotPossibleException(fastMechanism + " not supported by service");
            }
            // Should not fail, but fall back gracefully
            testConn.login();

            assertTrue(testConn.isAuthenticated(), "Connection should be authenticated after graceful fallback");
            assertEquals(1, invalidatedTokens.get(), "Expected the service to reject the token");
            Sasl2Module sasl2Module = testConn.getConnectionModuleFor(Sasl2ModuleDescriptor.class);
            assertFalse(sasl2Module.getSasl2AuthenticationResult().getUsedSaslMechanism() instanceof SaslHtMechanism,
                            "Expected a non-FAST mechanism to be used after the fallback");
        } finally {
            testConn.disconnect();
        }
    }

    @SmackIntegrationTest
    public void testFastMechanismsDisabledInConfiguration() throws Exception {
        ModularXmppClientToServerConnection testConn = getSpecificUnconnectedConnection(builder -> {
            ModularXmppClientToServerConnectionConfiguration.Builder modularBuilder =
                (ModularXmppClientToServerConnectionConfiguration.Builder) builder;
            modularBuilder.with(FastModuleDescriptor.Builder.class)
                .setAutoRequestToken(true)
                .buildModule();
            // Only enable non-FAST mechanisms.
            enableIfNotBlacklisted(modularBuilder, "SCRAM-SHA-512-PLUS");
            modularBuilder.addEnabledSaslMechanism("SCRAM-SHA-512");
            enableIfNotBlacklisted(modularBuilder, "SCRAM-SHA-256-PLUS");
            modularBuilder.addEnabledSaslMechanism("SCRAM-SHA-256");
            enableIfNotBlacklisted(modularBuilder, "SCRAM-SHA-1-PLUS");
            modularBuilder.addEnabledSaslMechanism("SCRAM-SHA-1");
        });

        // Login twice, as a FAST token received on the first login would be used on the second.
        for (int i = 1; i <= 2; i++) {
            try {
                testConn.connect();
                testConn.login();

                assertTrue(testConn.isAuthenticated(), "Connection should be authenticated on login #" + i);
                Sasl2Module sasl2Module = testConn.getConnectionModuleFor(Sasl2ModuleDescriptor.class);
                assertFalse(sasl2Module.getSasl2AuthenticationResult().getUsedSaslMechanism() instanceof SaslHtMechanism,
                                "Expected a non-FAST mechanism to be used on login #" + i);

                FastModule fastModule = testConn.getConnectionModuleFor(FastModuleDescriptor.class);
                assertNull(fastModule.getFastToken(),
                                "No FAST token should be requested for mechanisms disabled in the connection configuration");
            } finally {
                testConn.disconnect();
            }
        }
    }

    /**
     * The mechanisms with channel binding are blacklisted if Smack can not use 'tls-exporter' on the current platform.
     *
     * @param builder the builder of the configuration.
     * @param mechanism the name of the mechanism to enable.
     */
    private static void enableIfNotBlacklisted(ModularXmppClientToServerConnectionConfiguration.Builder builder,
                    String mechanism) {
        if (!SASLAuthentication.getBlacklistedSASLMechanisms().contains(mechanism)) {
            builder.addEnabledSaslMechanism(mechanism);
        }
    }
}
