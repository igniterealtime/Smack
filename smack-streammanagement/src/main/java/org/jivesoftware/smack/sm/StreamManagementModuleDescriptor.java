/*
 *
 * Copyright 2019-2026 Florian Schmaus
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
package org.jivesoftware.smack.sm;

import java.util.HashSet;
import java.util.Set;

import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModuleDescriptor;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.provider.ProviderManager;
import org.jivesoftware.smack.sm.StreamManagementModule.EnableStreamManagementStateDescriptor;
import org.jivesoftware.smack.sm.StreamManagementModule.InlineStreamManagementStateDescriptor;
import org.jivesoftware.smack.sm.StreamManagementModule.ResumeStreamStateDescriptor;
import org.jivesoftware.smack.sm.packet.StreamManagement;
import org.jivesoftware.smack.sm.packet.StreamManagement.Enabled;
import org.jivesoftware.smack.sm.packet.StreamManagement.Failed;
import org.jivesoftware.smack.sm.packet.StreamManagement.Resumed;
import org.jivesoftware.smack.sm.packet.StreamManagement.StreamManagementFeature;
import org.jivesoftware.smack.sm.provider.StreamManagementInlineResultProvider;
import org.jivesoftware.smack.sm.provider.StreamManagementNonzaProvider;
import org.jivesoftware.smack.sm.provider.StreamManagementStreamFeatureProvider;

/**
 * The descriptor of the Stream Management (XEP-0198) module for the modular connection. The module is part of the
 * default modules of a modular connection. Use the {@link Builder} to change its settings, for example
 *
 * <pre>{@code
 * ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = …;
 * configurationBuilder.with(StreamManagementModuleDescriptor.Builder.class)
 *     .setResumptionEnabled(false)
 *     .buildModule();
 * }</pre>
 *
 * @see StreamManagementModule
 */
public final class StreamManagementModuleDescriptor extends ModularXmppClientToServerConnectionModuleDescriptor {

    static {
        // The modular connection parses the stream management nonzas via their providers. Note that we also register
        // the provider of the stream feature here, even though this is also done by smack-tcp, since the module can
        // also be used with other transports.
        ProviderManager.addStreamFeatureProvider(StreamManagementFeature.QNAME,
                        new StreamManagementStreamFeatureProvider());
        ProviderManager.addNonzaProvider(StreamManagementNonzaProvider.EnabledProvider.INSTANCE);
        ProviderManager.addNonzaProvider(StreamManagementNonzaProvider.FailedProvider.INSTANCE);
        ProviderManager.addNonzaProvider(StreamManagementNonzaProvider.ResumedProvider.INSTANCE);
        ProviderManager.addNonzaProvider(StreamManagementNonzaProvider.AckAnswerProvider.INSTANCE);
        ProviderManager.addNonzaProvider(StreamManagementNonzaProvider.AckRequestProvider.INSTANCE);

        // The results of requests which were issued inline with SASL2 and Bind 2 are received as child elements.
        ProviderManager.addExtensionProvider(Enabled.ELEMENT, StreamManagement.NAMESPACE,
                        StreamManagementInlineResultProvider.EnabledProvider.INSTANCE);
        ProviderManager.addExtensionProvider(Failed.ELEMENT, StreamManagement.NAMESPACE,
                        StreamManagementInlineResultProvider.FailedProvider.INSTANCE);
        ProviderManager.addExtensionProvider(Resumed.ELEMENT, StreamManagement.NAMESPACE,
                        StreamManagementInlineResultProvider.ResumedProvider.INSTANCE);
    }

    private final boolean enabled;

    private final boolean resumptionEnabled;

    private final int preferredResumptionTime;

    private StreamManagementModuleDescriptor(Builder builder) {
        enabled = builder.enabled;
        resumptionEnabled = builder.resumptionEnabled;
        preferredResumptionTime = builder.preferredResumptionTime;
    }

    /**
     * Whether stream management is enabled if the server supports it.
     *
     * @return <code>true</code> if stream management is enabled.
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * Whether the resumption of streams is requested when stream management is enabled.
     *
     * @return <code>true</code> if stream resumption is enabled.
     */
    public boolean isResumptionEnabled() {
        return resumptionEnabled;
    }

    /**
     * The preferred maximum resumption time in seconds, as announced to the server.
     *
     * @return the preferred maximum resumption time in seconds, or a value less than one if there is no preference.
     */
    public int getPreferredResumptionTime() {
        return preferredResumptionTime;
    }

    @Override
    protected Set<Class<? extends StateDescriptor>> getStateDescriptors() {
        Set<Class<? extends StateDescriptor>> res = new HashSet<>();
        res.add(EnableStreamManagementStateDescriptor.class);
        res.add(ResumeStreamStateDescriptor.class);
        res.add(InlineStreamManagementStateDescriptor.class);
        return res;
    }

    @Override
    protected StreamManagementModule constructXmppConnectionModule(
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new StreamManagementModule(this, connectionInternal);
    }

    public static final class Builder extends ModularXmppClientToServerConnectionModuleDescriptor.Builder {

        private boolean enabled = true;

        private boolean resumptionEnabled = true;

        private int preferredResumptionTime = -1;

        // Invoked via reflection.
        @SuppressWarnings("UnusedMethod")
        private Builder(ModularXmppClientToServerConnectionConfiguration.Builder connectionConfigurationBuilder) {
            super(connectionConfigurationBuilder);
        }

        /**
         * Set if stream management should be enabled if the server supports it. The default is <code>true</code>.
         *
         * @param enabled if stream management should be enabled.
         * @return a reference to this builder.
         */
        public Builder setEnabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * Set if the resumption of streams should be requested when stream management is enabled. The default is
         * <code>true</code>.
         *
         * @param resumptionEnabled if stream resumption should be enabled.
         * @return a reference to this builder.
         */
        public Builder setResumptionEnabled(boolean resumptionEnabled) {
            this.resumptionEnabled = resumptionEnabled;
            return this;
        }

        /**
         * Set the preferred maximum resumption time in seconds, which is announced to the server. A value less than
         * one, which is the default, means that there is no preference.
         *
         * @param preferredResumptionTime the preferred maximum resumption time in seconds.
         * @return a reference to this builder.
         */
        public Builder setPreferredResumptionTime(int preferredResumptionTime) {
            this.preferredResumptionTime = preferredResumptionTime;
            return this;
        }

        @Override
        protected StreamManagementModuleDescriptor build() {
            return new StreamManagementModuleDescriptor(this);
        }
    }
}
