/*
 *
 * Copyright 2019-2021 Florian Schmaus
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
package org.jivesoftware.smack.c2s;

import java.util.List;

import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.SmackFuture;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

public abstract class XmppClientToServerTransport {

    protected final ModularXmppClientToServerConnectionInternal connectionInternal;

    protected XmppClientToServerTransport(ModularXmppClientToServerConnectionInternal connectionInternal) {
        this.connectionInternal = connectionInternal;
    }

    protected abstract void resetDiscoveredConnectionEndpoints();

    protected abstract List<SmackFuture<LookupConnectionEndpointsResult, Exception>> lookupConnectionEndpoints();

    protected abstract void loadConnectionEndpoints(LookupConnectionEndpointsSuccess lookupConnectionEndpointsSuccess);

    public abstract boolean hasUseableConnectionEndpoints();

    /**
     * Notify the transport that new outgoing data is available. Usually this method does not need to be called
     * explicitly, only if the filters are modified so that they potentially produced new data.
     */
    protected abstract void afterFiltersClosed();

    /**
     * Called by the CloseConnection state.
     */
    protected abstract void disconnect();

    /**
     * Check if this transport is still processing its previous connection, for example because one of its threads
     * still processes what was received via it. This is only asked while the connection is not connected, hence what
     * is still processed belongs to a connection which was closed, or to an attempt to connect which failed. The
     * connection is not connected again as long as this is the case.
     * <p>
     * This method is invoked while the monitor of the connection is held, repeatedly, every few milliseconds, as long
     * as it returns <code>true</code>. It must not block, and it has to return <code>false</code> once the processing
     * finished. The default implementation returns <code>false</code>.
     * </p>
     *
     * @return <code>true</code> if this transport is still processing its previous connection.
     */
    protected boolean isStillProcessingPreviousConnection() {
        return false;
    }

    protected abstract void notifyAboutNewOutgoingElements();

    /**
     * Check if this transport hands the data it sends and receives to the
     * {@link org.jivesoftware.smack.XmppInputOutputFilter}s of the connection. This is required for stream compression. The
     * default implementation returns <code>false</code>.
     *
     * @return <code>true</code> if this transport uses the filters.
     */
    protected boolean supportsInputOutputFilters() {
        return false;
    }

    public abstract SSLSession getSslSession();

    /**
     * Export keying material of the TLS connection used by this transport, see RFC 5705 and RFC 8446 § 7.5. The default
     * implementation returns <code>null</code>.
     *
     * @param label the label.
     * @param context the context, which may be empty.
     * @param length the number of bytes to export.
     * @return the exported keying material, or <code>null</code> if it can not be exported, for example because TLS is not
     *         used, or because there is no {@link TlsKeyingMaterialExporter} for the current platform.
     */
    protected byte[] exportTlsKeyingMaterial(String label, byte[] context, int length) {
        return null;
    }

    public boolean isTransportSecured() {
        return getSslSession() != null;
    }

    public abstract StreamOpenAndCloseFactory getStreamOpenAndCloseFactory();

    public abstract Stats getStats();

    public abstract static class Stats {
    }

    protected interface LookupConnectionEndpointsResult {
    }

    protected interface LookupConnectionEndpointsSuccess extends LookupConnectionEndpointsResult {
    }

    public interface LookupConnectionEndpointsFailed extends LookupConnectionEndpointsResult {
        // TODO: Add something like getExceptions() or getConnectionExceptions()?
    }

}
