/*
 *
 * Copyright 2018-2020 Florian Schmaus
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
package org.igniterealtime.smack.inttest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.InvocationTargetException;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.List;

import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.debugger.ReflectionDebuggerFactory;
import org.jivesoftware.smack.debugger.SmackDebuggerFactory;
import org.jivesoftware.smack.tcp.XmppTcpTransportModuleDescriptor;

import org.igniterealtime.smack.inttest.debugger.SinttestDebugger;

import org.junit.jupiter.api.Test;
import org.jxmpp.stringprep.XmppStringprepException;

public class SmackIntegrationTestXmppConnectionManagerTest {

    @Test
    public void simpleXmppConnectionDescriptorTest() throws ClassNotFoundException, NoSuchMethodException,
            SecurityException, IllegalAccessException, IllegalArgumentException, InvocationTargetException,
            KeyManagementException, NoSuchAlgorithmException, XmppStringprepException, InstantiationException {
        XmppConnectionDescriptor<
            ModularXmppClientToServerConnection,
            ModularXmppClientToServerConnectionConfiguration,
            ModularXmppClientToServerConnectionConfiguration.Builder
        > descriptor = XmppConnectionDescriptor.buildWith(
                        ModularXmppClientToServerConnection.class,
                        ModularXmppClientToServerConnectionConfiguration.class,
                        ModularXmppClientToServerConnectionConfiguration.Builder.class)
            .applyExtraConfiguration(b -> b.removeAllModules().addModule(XmppTcpTransportModuleDescriptor.class))
            .build();

        Configuration sinttestConfiguration = Configuration.builder().setService("example.org").build();
        ModularXmppClientToServerConnection connection = descriptor.construct(sinttestConfiguration);

        assertEquals("example.org", connection.getXMPPServiceDomain().toString());
    }

    @Test
    public void debuggerFactoryAppliedViaApplierTest() throws Exception {
        XmppConnectionDescriptor<
            ModularXmppClientToServerConnection,
            ModularXmppClientToServerConnectionConfiguration,
            ModularXmppClientToServerConnectionConfiguration.Builder
        > descriptor = XmppConnectionDescriptor.buildWith(
                        ModularXmppClientToServerConnection.class,
                        ModularXmppClientToServerConnectionConfiguration.class,
                        ModularXmppClientToServerConnectionConfiguration.Builder.class)
            .applyExtraConfiguration(b -> b.removeAllModules().addModule(XmppTcpTransportModuleDescriptor.class))
            .build();

        Configuration sinttestConfiguration = Configuration.builder()
                .setService("example.org")
                .setDebugger("standard")
                .build();

        SinttestDebugger sinttestDebugger = sinttestConfiguration.createSinttestDebugger(ZonedDateTime.now(), "test");
        assertNotNull(sinttestDebugger);
        SmackDebuggerFactory debuggerFactory = sinttestDebugger.getSmackDebuggerFactory();
        assertNotNull(debuggerFactory);

        ModularXmppClientToServerConnection connection = descriptor.construct(
                sinttestConfiguration,
                List.of(sinttestDebugger.getConnectionConfigurationBuilderApplier())
        );

        assertSame(debuggerFactory, connection.getConfiguration().getDebuggerFactory());
        assertNotEquals(ReflectionDebuggerFactory.INSTANCE, connection.getConfiguration().getDebuggerFactory());
    }

    @Test
    public void providedConnectionConfigurationAppliersAreNotModified() throws XmppStringprepException {
        ConnectionConfigurationBuilderApplier customApplier = builder -> builder.setUsernameAndPassword("custom", "custom")
                        .setPort(5223);
        // This collection is immutable.
        List<ConnectionConfigurationBuilderApplier> customAppliers = List.of(customApplier);

        List<ConnectionConfigurationBuilderApplier> appliers = XmppConnectionManager.createConnectionConfigurationAppliers(
                        "user", "password", null, customAppliers);

        ModularXmppClientToServerConnectionConfiguration.Builder builder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org");
        for (ConnectionConfigurationBuilderApplier applier : appliers) {
            applier.applyConfigurationTo(builder);
        }
        ModularXmppClientToServerConnectionConfiguration configuration = builder.build();
        assertEquals("user", configuration.getUsername().toString());
        assertEquals("password", configuration.getPassword());
        assertEquals(5223, configuration.getPort().intValue());
    }
}
