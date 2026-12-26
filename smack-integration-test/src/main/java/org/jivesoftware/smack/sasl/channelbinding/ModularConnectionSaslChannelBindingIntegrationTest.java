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

import org.jivesoftware.smack.bind2.Bind2ModuleDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.fast.FastModuleDescriptor;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Module;
import org.jivesoftware.smack.sasl.sasl2.Sasl2ModuleDescriptor;

import org.igniterealtime.smack.inttest.SmackIntegrationTestEnvironment;
import org.igniterealtime.smack.inttest.annotations.SmackIntegrationTest;
import org.igniterealtime.smack.inttest.annotations.SpecificationReference;

@SpecificationReference(document = "XEP-0440", version = "1.0.0")
public class ModularConnectionSaslChannelBindingIntegrationTest
                extends AbstractSaslChannelBindingIntegrationTest<ModularXmppClientToServerConnection> {

    public ModularConnectionSaslChannelBindingIntegrationTest(SmackIntegrationTestEnvironment environment) throws Exception {
        super(environment, ModularXmppClientToServerConnection.class);
    }

    @SmackIntegrationTest
    public void loginWithSasl() throws Exception {
        loginWithEveryMechanism(builder -> ((ModularXmppClientToServerConnectionConfiguration.Builder) builder)
                        .removeModule(FastModuleDescriptor.class)
                        .removeModule(Bind2ModuleDescriptor.class)
                        .removeModule(Sasl2ModuleDescriptor.class));
    }

    /**
     * This uses SASL2 if it is supported by the service.
     *
     * @throws Exception if an exception occurs.
     */
    @SmackIntegrationTest
    public void loginWithSasl2() throws Exception {
        loginWithEveryMechanism(builder -> { });
    }

    @Override
    String getUsedMechanism(ModularXmppClientToServerConnection connection) {
        Sasl2Module sasl2Module = connection.getConnectionModuleFor(Sasl2ModuleDescriptor.class);
        if (sasl2Module != null && sasl2Module.getSasl2AuthenticationResult() != null) {
            return sasl2Module.getSasl2AuthenticationResult().getUsedSaslMechanism().getName();
        }
        return super.getUsedMechanism(connection);
    }
}
