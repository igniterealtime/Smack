/*
 *
 * Copyright 2018-2026 Florian Schmaus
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
package org.jivesoftware.smack.compression;

import org.jivesoftware.smack.ConnectionConfiguration;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.FailedNonzaException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.AuthenticatedAndResourceBoundStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.AuthenticatedButUnboundStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.ResourceBindingStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModule;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.compress.packet.Compress;
import org.jivesoftware.smack.compress.packet.Compressed;
import org.jivesoftware.smack.compress.packet.Failure;
import org.jivesoftware.smack.fsm.State;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.sasl.sasl2.Sasl2Module.Sasl2AuthStateDescriptor;

public class CompressionModule extends ModularXmppClientToServerConnectionModule<CompressionModuleDescriptor> {

    private static final String ENABLE_STREAM_MANAGEMENT_STATE_DESCRIPTOR = "org.jivesoftware.smack.sm.StreamManagementModule$EnableStreamManagementStateDescriptor";

    /**
     * The filter which has to be added once the server confirmed that compression is enabled. This is set by the thread
     * which performs the login, and used by the one which reads from the transport. It is only accessed while
     * {@link #filterToAddLock} is held.
     */
    private XmppInputOutputFilter filterToAdd;

    /**
     * The lock guarding {@link #filterToAdd}. It is also held while the filter is added. Otherwise the filter could be added
     * after a failed login already caused the connection to be shut down, and it would be used by the next connection.
     */
    private final Object filterToAddLock = new Object();

    protected CompressionModule(CompressionModuleDescriptor moduleDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        super(moduleDescriptor, connectionInternal);

        // This is invoked by the thread which reads from the transport, before it processes what follows. Adding the
        // filter only once the thread which performs the login got the response would be too late: the server may send
        // compressed data right after its response.
        connectionInternal.addNonzaListener(Compressed.class, compressed -> addFilterIfRequested());
    }

    @Override
    protected boolean mayRestartStreamAfterResourceBinding() {
        // See CompressionAfterBind2State. Whether the server offers compression is only known after the authentication.
        return connectionInternal.connection.getConfiguration().isCompressionEnabled()
                        && connectionInternal.areXmppInputOutputFiltersSupported();
    }

    private void addFilterIfRequested() {
        synchronized (filterToAddLock) {
            if (filterToAdd == null) {
                return;
            }
            connectionInternal.addXmppInputOutputFilter(filterToAdd);
            filterToAdd = null;
        }
    }

    private void setFilterToAdd(XmppInputOutputFilter filter) {
        synchronized (filterToAddLock) {
            filterToAdd = filter;
        }
    }

    public static final class CompressionStateDescriptor extends StateDescriptor {
        private CompressionStateDescriptor() {
            super(CompressionModule.CompressionState.class, 138);
            addPredeccessor(AuthenticatedButUnboundStateDescriptor.class);
            addSuccessor(AuthenticatedButUnboundStateDescriptor.class);
            declarePrecedenceOver(ResourceBindingStateDescriptor.class);
        }

        @Override
        protected State constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            CompressionModule compressionModule = connectionInternal.connection.getConnectionModuleFor(CompressionModuleDescriptor.class);
            return compressionModule.constructCompressionState(this, connectionInternal);
        }
    }

    /**
     * Descriptor of the state which enables compression if the resource was already bound as part of the SASL2
     * authentication, via Bind 2 (XEP-0386).
     * <p>
     * Enabling compression requires a new stream. RFC 6120 § 7.3.2 does not allow this after resource binding, and XEP-0386
     * does not mention it. However, servers which support Bind 2 and compression, like ejabberd and Prosody, offer
     * compression in this case, and the resource stays bound. Note that this does not apply to stream management: if it
     * was enabled for the previous stream, then it depends on the server whether it still is. Hence stream management
     * must only be enabled after this state.
     * </p>
     */
    public static final class CompressionAfterBind2StateDescriptor extends StateDescriptor {
        private CompressionAfterBind2StateDescriptor() {
            super(CompressionModule.CompressionAfterBind2State.class, 138);
            addPredeccessor(Sasl2AuthStateDescriptor.class);
            addSuccessor(AuthenticatedAndResourceBoundStateDescriptor.class);
            declarePrecedenceOver(AuthenticatedAndResourceBoundStateDescriptor.class);
            // The descriptor is referenced by name, as it is part of smack-streammanagement.
            declarePrecedenceOver(ENABLE_STREAM_MANAGEMENT_STATE_DESCRIPTOR);
        }

        @Override
        protected State constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            CompressionModule compressionModule = connectionInternal.connection.getConnectionModuleFor(CompressionModuleDescriptor.class);
            return compressionModule.constructCompressionAfterBind2State(this, connectionInternal);
        }
    }

    private CompressionState constructCompressionState(CompressionStateDescriptor stateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new CompressionState(stateDescriptor, connectionInternal);
    }

    private CompressionAfterBind2State constructCompressionAfterBind2State(
                    CompressionAfterBind2StateDescriptor stateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new CompressionAfterBind2State(stateDescriptor, connectionInternal);
    }

    private abstract class AbstractCompressionState extends State {
        private XmppCompressionFactory selectedCompressionFactory;
        private XmppInputOutputFilter usedXmppInputOutputCompressionFitler;

        private AbstractCompressionState(StateDescriptor stateDescriptor, ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(
                        WalkStateGraphContext walkStateGraphContext) {
            final ConnectionConfiguration config = connectionInternal.connection.getConfiguration();
            if (!config.isCompressionEnabled()) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream compression disabled by connection configuration");
            }

            if (!connectionInternal.areXmppInputOutputFiltersSupported()) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream compression not supported by the transport");
            }

            Compress.Feature compressFeature = connectionInternal.connection.getFeature(Compress.Feature.class);
            if (compressFeature == null) {
                return new StateTransitionResult.TransitionImpossibleReason("Stream compression not supported or enabled by service");
            }

            selectedCompressionFactory = XmppCompressionManager.getBestFactory(compressFeature);
            if (selectedCompressionFactory == null) {
                return new StateTransitionResult.TransitionImpossibleReason(
                                "No matching compression factory for " + compressFeature.getMethods());
            }

            usedXmppInputOutputCompressionFitler = selectedCompressionFactory.fabricate(config);

            return null;
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws InterruptedException, SmackException, XMPPException {
            final String compressionMethod = selectedCompressionFactory.getCompressionMethod();

            // The server compresses, and expects compressed data, right after its response. And a new stream has to be
            // opened first. Hence nothing else must be sent in between.
            connectionInternal.beginStreamTransition();
            setFilterToAdd(usedXmppInputOutputCompressionFitler);
            try {
                connectionInternal.sendAndWaitForResponse(new Compress(compressionMethod), Compressed.class, Failure.class);
            } catch (FailedNonzaException e) {
                // A failed negotiation is not an unrecoverable error, see XEP-0138 § 2. The stream is still usable, so
                // carry on without compression.
                resetState();
                connectionInternal.endStreamTransition();
                return new StateTransitionResult.Failure("Service refused to enable " + compressionMethod
                                + " compression: " + e.getNonza().toXML());
            }

            connectionInternal.newStreamOpenWaitForFeaturesSequence("server stream features after compression enabled");

            connectionInternal.endStreamTransition();

            connectionInternal.setCompressionEnabled(true);

            return new CompressionTransitionSuccessResult(compressionMethod);
        }

        @Override
        public void resetState() {
            setFilterToAdd(null);
            selectedCompressionFactory = null;
            usedXmppInputOutputCompressionFitler = null;
            connectionInternal.setCompressionEnabled(false);
        }
    }

    private final class CompressionState extends AbstractCompressionState {
        private CompressionState(CompressionStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }
    }

    private final class CompressionAfterBind2State extends AbstractCompressionState {
        private CompressionAfterBind2State(CompressionAfterBind2StateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(
                        WalkStateGraphContext walkStateGraphContext) {
            if (!connectionInternal.isResourceBound()) {
                return new StateTransitionResult.TransitionImpossibleReason("No resource bound");
            }

            if (walkStateGraphContext.isStreamResumed()) {
                // There are no stream features after a stream was resumed inline (XEP-0198 § 9.2), the ones we know are
                // those from before the authentication. And ejabberd disables stream management if compression is enabled.
                return new StateTransitionResult.TransitionImpossibleReason("Stream was resumed");
            }

            return super.isTransitionToPossible(walkStateGraphContext);
        }
    }

    public static final class CompressionTransitionSuccessResult extends StateTransitionResult.Success {
        private final String compressionMethod;

        private CompressionTransitionSuccessResult(String compressionMethod) {
            super(compressionMethod + " compression enabled");
            this.compressionMethod = compressionMethod;
        }

        public String getCompressionMethod() {
            return compressionMethod;
        }
    }
}
