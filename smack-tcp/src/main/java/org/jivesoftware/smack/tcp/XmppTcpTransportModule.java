/*
 *
 * Copyright 2019-2024 Florian Schmaus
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
package org.jivesoftware.smack.tcp;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectableChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NoResponseException;
import org.jivesoftware.smack.SmackException.SecurityRequiredByClientException;
import org.jivesoftware.smack.SmackException.SecurityRequiredByServerException;
import org.jivesoftware.smack.SmackException.SmackCertificateException;
import org.jivesoftware.smack.SmackException.SmackWrappedException;
import org.jivesoftware.smack.SmackFuture;
import org.jivesoftware.smack.SmackFuture.InternalSmackFuture;
import org.jivesoftware.smack.SmackReactor.SelectionKeyAttachment;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.ConnectedButUnauthenticatedStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection.LookupRemoteConnectionEndpointsStateDescriptor;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModule;
import org.jivesoftware.smack.c2s.StreamOpenAndCloseFactory;
import org.jivesoftware.smack.c2s.XmppClientToServerTransport;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.WalkStateGraphContext;
import org.jivesoftware.smack.debugger.SmackDebugger;
import org.jivesoftware.smack.fsm.State;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.fsm.StateTransitionResult;
import org.jivesoftware.smack.internal.DebugXmlPrinter;
import org.jivesoftware.smack.internal.SmackTlsContext;
import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.packet.AbstractStreamClose;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StartTls;
import org.jivesoftware.smack.packet.StreamClose;
import org.jivesoftware.smack.packet.StreamOpen;
import org.jivesoftware.smack.packet.TlsFailure;
import org.jivesoftware.smack.packet.TlsProceed;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.tcp.XmppTcpTransportModule.XmppTcpNioTransport.DiscoveredTcpEndpoints;
import org.jivesoftware.smack.tcp.rce.RemoteXmppTcpConnectionEndpoints;
import org.jivesoftware.smack.tcp.rce.RemoteXmppTcpConnectionEndpoints.Result;
import org.jivesoftware.smack.tcp.rce.Rfc6120TcpRemoteConnectionEndpoint;
import org.jivesoftware.smack.util.CollectionUtil;
import org.jivesoftware.smack.util.StringUtils;
import org.jivesoftware.smack.util.UTF8;
import org.jivesoftware.smack.util.XmlStringBuilder;
import org.jivesoftware.smack.util.rce.RemoteConnectionEndpointLookupFailure;

import org.jxmpp.jid.DomainBareJid;
import org.jxmpp.jid.Jid;
import org.jxmpp.jid.util.JidUtil;
import org.jxmpp.xml.splitter.Utf8ByteXmppXmlSplitter;
import org.jxmpp.xml.splitter.XmlPrettyPrinter;
import org.jxmpp.xml.splitter.XmlPrinter;
import org.jxmpp.xml.splitter.XmppElementCallback;
import org.jxmpp.xml.splitter.XmppXmlSplitter;

public class XmppTcpTransportModule extends ModularXmppClientToServerConnectionModule<XmppTcpTransportModuleDescriptor> {

    private static final Logger LOGGER = Logger.getLogger(XmppTcpTransportModule.class.getName());

    private static final int CALLBACK_MAX_BYTES_READ = 10 * 1024 * 1024;
    static final int CALLBACK_MAX_BYTES_WRITEN = CALLBACK_MAX_BYTES_READ;

    private static final int MAX_ELEMENT_SIZE = 64 * 1024;

    private static final int MAX_PENDING_NETWORK_OUTGOING_BYTES = 8096;

    private final XmppTcpNioTransport tcpNioTransport;

    /**
     * The selection key, the socket channel and the remote address of the current connection. These fields are only
     * written while the monitor of the connection is held, that is, by the threads which connect or disconnect. They
     * are volatile as they are read by other threads. Note that the channel selected callback, which does not hold
     * the monitor of the connection, must neither write these fields nor rely on them: the connection may be closed,
     * and even be established again, while the callback is performed. The callback uses the selection key and the
     * channel it was invoked with instead.
     */
    private volatile SelectionKey selectionKey;
    private volatile SocketChannel socketChannel;
    private volatile InetSocketAddress remoteAddress;

    /**
     * The TLS state of the current connection, if TLS is, or is about to be, established. This is volatile as the
     * state is published to the thread performing the channel selected callback, which initiates the TLS handshake,
     * see {@link #initiateTlsHandshakeIfRequired()}.
     */
    private volatile TlsState tlsState;

    // The state of the currently outgoing element is kept in fields, as writing an element may span multiple channel
    // selected callbacks.
    private Iterator<CharSequence> outgoingCharSequenceIterator;
    private TopLevelStreamElement currentlyOutgoingTopLevelStreamElement;
    private StringBuilder outgoingStreamForDebugger;

    private final List<TopLevelStreamElement> currentlyOutgoingElements = new ArrayList<>();
    private final IdentityHashMap<ByteBuffer, List<TopLevelStreamElement>> bufferToElementMap = new IdentityHashMap<>();

    private ByteBuffer outgoingBuffer;
    private ByteBuffer filteredOutgoingBuffer;
    private final List<ByteBuffer> networkOutgoingBuffers = new ArrayList<>();
    private long networkOutgoingBuffersBytes;

    // TODO: Make the size of the incomingBuffer configurable.
    private final ByteBuffer incomingBuffer = ByteBuffer.allocateDirect(2 * 4096);

    /**
     * The lock which is held while the channel selected callback is performed. It guards the state of the stream,
     * which is the state reset by {@link #resetStreamState()}.
     * <p>
     * A reactor thread which reports a connection error holds this lock while it acquires the monitor of the
     * connection, in order to shut the connection down. Hence a thread which holds the monitor of the connection, as
     * the threads which connect, log in or disconnect do, must not wait for this lock, as this may cause a deadlock.
     * What such a thread wants to be done while this lock is held has to be performed by the channel selected
     * callback instead, see for example {@link #initiateTlsHandshakeIfRequired()}.
     * </p>
     * <p>
     * This also applies to {@link #resetStreamState()}, which is invoked when the connection is established: it only
     * tries to acquire this lock. That the lock is available is ensured beforehand: a connection does not connect,
     * and releases its monitor while it waits, as long as a callback of its previous connection is performed, see
     * {@link XmppTcpNioTransport#isStillProcessingPreviousConnection()}.
     * </p>
     */
    private final ReentrantLock channelSelectedCallbackLock = new ReentrantLock();

    private long totalBytesRead;
    private long totalBytesWritten;
    private long totalBytesReadAfterFilter;
    private long totalBytesWrittenBeforeFilter;
    private long networkWriteCalls;
    private long handledChannelSelectedCallbacks;
    private long callbackPreemtBecauseBytesWritten;
    private long callbackPreemtBecauseBytesRead;
    private int sslEngineDelegatedTasks;
    private int maxPendingSslEngineDelegatedTasks;

    private final LongAdder setWriteInterestAfterChannelSelectedCallback = new LongAdder();
    private final LongAdder reactorThreadAlreadyRacing = new LongAdder();
    private final LongAdder afterOutgoingElementsQueueModifiedSetInterestOps = new LongAdder();
    private final LongAdder rejectedChannelSelectedCallbacks = new LongAdder();

    private Jid lastDestinationAddress;

    private boolean pendingInputFilterData;
    private boolean pendingOutputFilterData;

    private boolean pendingWriteInterestAfterRead;

    /**
     * Whether the most recent channel selected callback requested the write interest because the transport or its
     * filters still hold outgoing data. This is written while the lock of the callback is held, and read without it
     * by a callback which was overtaken by a callback of another thread: a reactor thread, or the thread of
     * {@link #callChannelSelectedCallback(boolean, boolean)}.
     */
    private volatile boolean writeInterestRequestedByCallback;

    /**
     * Whether the server closed its XMPP stream of the current connection.
     */
    private boolean incomingStreamClosed;

    /**
     * Whether we started to close our XMPP stream of the current connection.
     */
    private boolean outgoingStreamClosed;

    /**
     * Whether the server closed the TCP connection, or at least its direction of the connection, after the XMPP stream
     * was closed. There is nothing more to read from the channel if this is set, but there may be still something to
     * write. Marked volatile as it is also read by threads which notify us about new outgoing elements.
     */
    private volatile boolean incomingChannelClosed;

    /**
     * The splitter of the incoming stream. A new splitter is created for every connection, see
     * {@link #resetStreamState()}.
     */
    private Utf8ByteXmppXmlSplitter splitter;

    /**
     * The printer of the outgoing stream, only used if a debugger is installed. A new printer is created for every
     * connection, see {@link #resetStreamState()}.
     */
    private DebugXmlPrinter outputDebugXmlPrinter;

    private static final Level STREAM_OPEN_CLOSE_DEBUG_LOG_LEVEL = Level.FINER;

    XmppTcpTransportModule(XmppTcpTransportModuleDescriptor moduleDescriptor, ModularXmppClientToServerConnectionInternal connectionInternal) {
        super(moduleDescriptor, connectionInternal);

        tcpNioTransport = new XmppTcpNioTransport(connectionInternal);

        createSplitters();
    }

    private void createSplitters() {
        XmlPrinter incomingDebugPrettyPrinter = null;
        final SmackDebugger debugger = connectionInternal.smackDebugger;
        if (debugger != null) {
            // Incoming stream debugging.
            incomingDebugPrettyPrinter = XmlPrettyPrinter.builder()
                    .setPrettyWriter(sb -> debugger.incomingStreamSink(sb))
                    .build();

            // Outgoing stream debugging.
            outputDebugXmlPrinter = new DebugXmlPrinter(debugger::outgoingStreamSink);
        }

        XmppXmlSplitter xmppXmlSplitter = new XmppXmlSplitter(MAX_ELEMENT_SIZE, xmppElementCallback,
                incomingDebugPrettyPrinter);
        // XMPP entities must not accept processing instructions, see RFC 6120 § 11.1. This also rejects XML
        // declarations within an element, which would otherwise cause the splitter to start over, and to treat the
        // remaining content of that element as top-level elements. It requires that every connection uses a new
        // splitter, as a previous connection may have been lost while an element was only partially received.
        xmppXmlSplitter.setRejectProcessingInstructions(true);
        splitter = new Utf8ByteXmppXmlSplitter(xmppXmlSplitter);
    }

    /**
     * Reset the state which belongs to the XMPP stream of a particular TCP connection. A connection may get
     * terminated while an element is only partially written or received. The remains of those elements must not leak
     * into the stream of the next connection.
     *
     * @throws IOException if a channel selected callback of the previous connection is still being performed.
     */
    private void resetStreamState() throws IOException {
        // We hold the monitor of the connection at this point, hence we must not wait for the lock of the channel
        // selected callback, see there. There is usually no need to: connect() waited, with the monitor released,
        // until the callback of the previous connection finished. And a callback of the previous connection which is
        // invoked later on notices that its selection key is no longer valid, before it acquires the lock.
        // The lock is therefore only unavailable if the connection is connected by the very thread which performs
        // the callback, for example by a stanza filter, in which case we would reset the state the callback is
        // working with. Or, for an instant, if a callback checked its selection key right before the previous
        // connection was closed. Connecting fails in both cases.
        if (channelSelectedCallbackLock.isHeldByCurrentThread() || !channelSelectedCallbackLock.tryLock()) {
            throw new IOException("Can not connect " + connectionInternal.connection
                            + " while a channel selected callback of its previous connection is still being performed");
        }
        try {
            outgoingCharSequenceIterator = null;
            currentlyOutgoingTopLevelStreamElement = null;
            outgoingStreamForDebugger = null;
            currentlyOutgoingElements.clear();
            bufferToElementMap.clear();

            outgoingBuffer = null;
            filteredOutgoingBuffer = null;
            networkOutgoingBuffers.clear();
            networkOutgoingBuffersBytes = 0;

            lastDestinationAddress = null;

            pendingInputFilterData = pendingOutputFilterData = false;
            pendingWriteInterestAfterRead = false;
            writeInterestRequestedByCallback = false;

            incomingStreamClosed = outgoingStreamClosed = false;
            incomingChannelClosed = false;

            createSplitters();
        } finally {
            channelSelectedCallbackLock.unlock();
        }
    }

    private final XmppElementCallback xmppElementCallback = new XmppElementCallback() {
        private String streamOpen;
        private String streamClose;

        @Override
        public void onCompleteElement(String completeElement) {
            assert streamOpen != null;
            assert streamClose != null;

            connectionInternal.withSmackDebugger(debugger -> debugger.onIncomingElementCompleted());

            String wrappedCompleteElement = streamOpen + completeElement + streamClose;
            connectionInternal.parseAndProcessElement(wrappedCompleteElement);
        }


        @Override
        public void streamOpened(String prefix, Map<String, String> attributes) {
            if (LOGGER.isLoggable(STREAM_OPEN_CLOSE_DEBUG_LOG_LEVEL)) {
                LOGGER.log(STREAM_OPEN_CLOSE_DEBUG_LOG_LEVEL,
                                "Stream of " + this + " opened. prefix=" + prefix + " attributes=" + attributes);
            }

            final String prefixXmlns = "xmlns:" + prefix;
            // TODO: Use the return value of onStreamOpen(), which now returns the
            // corresponding stream close tag, instead of creating it here.
            final StringBuilder streamClose = new StringBuilder(32);
            final StringBuilder streamOpen = new StringBuilder(256);

            streamOpen.append('<');
            streamClose.append("</");
            if (StringUtils.isNotEmpty(prefix)) {
                streamOpen.append(prefix).append(':');
                streamClose.append(prefix).append(':');
            }
            streamOpen.append("stream");
            streamClose.append("stream>");
            for (Map.Entry<String, String> entry : attributes.entrySet()) {
                String attributeName = entry.getKey();
                String attributeValue = entry.getValue();
                switch (attributeName) {
                case "to":
                case "from":
                case "id":
                case "version":
                    break;
                case "xml:lang":
                    streamOpen.append(" xml:lang='").append(attributeValue).append('\'');
                    break;
                case "xmlns":
                    streamOpen.append(" xmlns='").append(attributeValue).append('\'');
                    break;
                default:
                    if (attributeName.equals(prefixXmlns)) {
                        streamOpen.append(' ').append(prefixXmlns).append("='").append(attributeValue).append('\'');
                        break;
                    }
                    LOGGER.info("Unknown <stream/> attribute: " + attributeName);
                    break;
                }
            }
            streamOpen.append('>');

            this.streamOpen = streamOpen.toString();
            this.streamClose = streamClose.toString();

            connectionInternal.onStreamOpen(this.streamOpen);
        }

        @Override
        public void streamClosed() {
            if (LOGGER.isLoggable(STREAM_OPEN_CLOSE_DEBUG_LOG_LEVEL)) {
                LOGGER.log(STREAM_OPEN_CLOSE_DEBUG_LOG_LEVEL, "Stream of " + this + " closed");
            }

            // Note that this callback is invoked while the channel selected callback lock is held.
            incomingStreamClosed = true;

            connectionInternal.onStreamClosed();
        }
    };

    /**
     * Write received data, which was already processed by the filters, to the splitter. During a stream transition,
     * processing an element may add a filter, for example the one which decompresses. The data after this element, which
     * may have been read together with it, has to be processed by the new filter first.
     *
     * @param data the received data.
     * @throws IOException if the data is invalid.
     */
    private void writeToSplitter(ByteBuffer data) throws IOException {
        while (data != null && data.hasRemaining() && connectionInternal.isStreamTransitionInProgress()) {
            final int endOfTag = indexOfEndOfTag(data);
            if (endOfTag < 0) {
                break;
            }

            // An element is only complete, and hence only processed, once the splitter received the '>' of its last tag.
            ByteBuffer dataUpToEndOfTag = data.duplicate();
            ((java.nio.Buffer) dataUpToEndOfTag).limit(endOfTag + 1);
            ((java.nio.Buffer) data).position(endOfTag + 1);

            final XmppInputOutputFilter previousFirstFilter = getFirstFilter();
            splitter.write(dataUpToEndOfTag);
            data = applyFiltersAddedBefore(previousFirstFilter, data);
        }

        if (data != null && data.hasRemaining()) {
            splitter.write(data);
        }
    }

    private static int indexOfEndOfTag(ByteBuffer data) {
        // The byte of '>' is never part of the encoding of another character in UTF-8.
        for (int i = data.position(); i < data.limit(); i++) {
            if (data.get(i) == '>') {
                return i;
            }
        }
        return -1;
    }

    private XmppInputOutputFilter getFirstFilter() {
        ListIterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterBeginIterator();
        return it.hasNext() ? it.next() : null;
    }

    /**
     * Apply the filters which were added since the given filter was the first one. New filters are always added at the
     * beginning, that is, received data is handed to them last.
     *
     * @param previousFirstFilter the filter which was the first one, or <code>null</code> if there was none.
     * @param data the data to process.
     * @return the data after it was processed by the added filters, or <code>null</code> if there is none.
     * @throws IOException if a filter throws.
     */
    @SuppressWarnings("ReferenceEquality")
    private ByteBuffer applyFiltersAddedBefore(XmppInputOutputFilter previousFirstFilter, ByteBuffer data)
                    throws IOException {
        ListIterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterBeginIterator();
        while (it.hasNext()) {
            if (it.next() == previousFirstFilter) {
                it.previous();
                break;
            }
        }

        while (it.hasPrevious()) {
            if (data == null || !data.hasRemaining()) {
                return null;
            }
            data = it.previous().input(data);
            if (data != null) {
                ((java.nio.Buffer) data).flip();
            }
        }

        return data;
    }

    @SuppressWarnings("ReferenceEquality")
    private void onChannelSelected(SelectableChannel selectedChannel, SelectionKey selectedSelectionKey) {
        SocketChannel selectedSocketChannel = (SocketChannel) selectedChannel;
        // We are *always* interested in OP_READ.
        int newInterestedOps = SelectionKey.OP_READ;
        boolean newPendingOutputFilterData = false;

        if (!selectedSelectionKey.isValid()) {
            // This is a callback for the selection key of a previous connection, which was cancelled when the
            // connection was closed. Such a callback has nothing to do, and it must not even acquire the lock, as a
            // thread which establishes the next connection expects the lock to be available.
            return;
        }

        if (!channelSelectedCallbackLock.tryLock()) {
            rejectedChannelSelectedCallbacks.increment();
            return;
        }

        handledChannelSelectedCallbacks++;

        long callbackBytesRead = 0;
        long callbackBytesWritten = 0;

        try {
            if (!selectedSelectionKey.isValid()) {
                // The connection was closed right after the selection key was checked above. The state of this
                // transport may already belong to a new connection, hence we must not touch it.
                return;
            }

            initiateTlsHandshakeIfRequired();

            if (incomingChannelClosed) {
                // There is nothing more to read, and we would be selected over and over again if we would be still
                // interested in reads.
                newInterestedOps = 0;
            }

            boolean destinationAddressChanged = false;
            boolean isLastPartOfElement = false;
            // Set if there was no further outgoing element, even though we assumed that there is one.
            boolean noFurtherOutgoingElement = false;
            // Whether we announced to the filters that more data is available, when we handed them data the last time.
            boolean moreDataAnnouncedToFilters = false;

            writeLoop: while (true) {
                final boolean moreDataAvailable = outgoingCharSequenceIterator != null
                                || (!noFurtherOutgoingElement && connectionInternal.hasPendingOutgoingElements());

                if (filteredOutgoingBuffer != null) {
                    networkOutgoingBuffers.add(filteredOutgoingBuffer);
                    networkOutgoingBuffersBytes += filteredOutgoingBuffer.remaining();

                    filteredOutgoingBuffer = null;
                }

                // Gather the outgoing data, so that it is written with as few write() syscalls as possible. Write the
                // gathered data if no more data is available, if it reached MAX_PENDING_NETWORK_OUTGOING_BYTES, or if a
                // filter is installed. Hence the gathering here only takes effect while no filter is installed, e.g.,
                // before STARTTLS or if TLS is disabled. Once a filter is installed, it gathers its input itself until
                // moreDataAvailable is false, e.g., TLS wraps it into a single record, and its output is written right
                // away. This is also required, as the last filter may reuse its output buffer on its next invocation
                // (see XmppInputOutputFilter.output()). The price is that multiple TLS records are not combined into
                // one write() call, if more than TlsState.MAX_PENDING_OUTPUT_BYTES are sent at once.
                final boolean writeNetworkOutgoingBuffers = !networkOutgoingBuffers.isEmpty() && outgoingBuffer == null
                                && (!moreDataAvailable
                                    || networkOutgoingBuffersBytes >= MAX_PENDING_NETWORK_OUTGOING_BYTES
                                    || connectionInternal.getXmppInputOutputFilterBeginIterator().hasNext());

                if (writeNetworkOutgoingBuffers) {
                    ByteBuffer[] output = networkOutgoingBuffers.toArray(new ByteBuffer[networkOutgoingBuffers.size()]);
                    long bytesWritten;
                    try {
                        bytesWritten = selectedSocketChannel.write(output);
                        networkWriteCalls++;
                    } catch (IOException e) {
                        // We have seen here so far
                        // - IOException "Broken pipe"
                        handleReadWriteIoException(e, selectedSocketChannel, selectedSelectionKey);
                        break;
                    }

                    if (bytesWritten == 0) {
                        newInterestedOps |= SelectionKey.OP_WRITE;
                        break;
                    }

                    callbackBytesWritten += bytesWritten;

                    networkOutgoingBuffersBytes -= bytesWritten;

                    List<? extends Buffer> prunedBuffers = pruneBufferList(networkOutgoingBuffers);

                    for (Buffer prunedBuffer : prunedBuffers) {
                        List<TopLevelStreamElement> sendElements = bufferToElementMap.remove(prunedBuffer);
                        if (sendElements == null) {
                            continue;
                        }
                        for (TopLevelStreamElement elementJustSend : sendElements) {
                            connectionInternal.fireFirstLevelElementSendListeners(elementJustSend);
                        }
                    }

                    // Prevent one callback from dominating the reactor thread. Break out of the write-loop if we have
                    // written a certain amount.
                    if (callbackBytesWritten > CALLBACK_MAX_BYTES_WRITEN) {
                        newInterestedOps |= SelectionKey.OP_WRITE;
                        callbackPreemtBecauseBytesWritten++;
                        break;
                    }
                } else if (outgoingBuffer != null || pendingOutputFilterData) {
                    pendingOutputFilterData = false;

                    if (outgoingBuffer != null) {
                        totalBytesWrittenBeforeFilter += outgoingBuffer.remaining();
                        if (isLastPartOfElement) {
                            assert currentlyOutgoingTopLevelStreamElement != null;
                            currentlyOutgoingElements.add(currentlyOutgoingTopLevelStreamElement);
                            // The element is now tracked by currentlyOutgoingElements, do not keep it alive any longer.
                            currentlyOutgoingTopLevelStreamElement = null;
                        }
                    }

                    ByteBuffer outputFilterInputData = outgoingBuffer;
                    // We can now null the outgoingBuffer since the filter step will take care of it from now on.
                    outgoingBuffer = null;

                    moreDataAnnouncedToFilters = moreDataAvailable;

                    for (ListIterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterBeginIterator(); it.hasNext();) {
                        XmppInputOutputFilter inputOutputFilter = it.next();
                        XmppInputOutputFilter.OutputResult outputResult;
                        try {
                            outputResult = inputOutputFilter.output(outputFilterInputData, isLastPartOfElement,
                                    destinationAddressChanged, moreDataAvailable);
                        } catch (IOException e) {
                            connectionInternal.notifyConnectionError(e);
                            break writeLoop;
                        }
                        newPendingOutputFilterData |= outputResult.pendingFilterData;
                        outputFilterInputData = outputResult.filteredOutputData;
                        if (outputFilterInputData != null) {
                            ((java.nio.Buffer) outputFilterInputData).flip();
                        }
                    }

                    // It is ok if outputFilterInputData is 'null' here, this is expected behavior.
                    if (outputFilterInputData != null && outputFilterInputData.hasRemaining()) {
                        filteredOutgoingBuffer = outputFilterInputData;
                    } else {
                        filteredOutgoingBuffer = null;
                    }

                    // If the filters did eventually not produce any output data but if there is
                    // pending output data then we have a pending write request after read.
                    if (filteredOutgoingBuffer == null && newPendingOutputFilterData) {
                        pendingWriteInterestAfterRead = true;
                    }

                    if (filteredOutgoingBuffer != null && isLastPartOfElement) {
                        bufferToElementMap.put(filteredOutgoingBuffer, new ArrayList<>(currentlyOutgoingElements));
                        currentlyOutgoingElements.clear();
                    }

                    // Reset that the destination address has changed.
                    if (destinationAddressChanged) {
                        destinationAddressChanged = false;
                    }
                } else if (outgoingCharSequenceIterator != null) {
                    CharSequence nextCharSequence = outgoingCharSequenceIterator.next();
                    outgoingBuffer = UTF8.encode(nextCharSequence);
                    if (!outgoingCharSequenceIterator.hasNext()) {
                        outgoingCharSequenceIterator = null;
                        isLastPartOfElement = true;
                    } else {
                        isLastPartOfElement = false;
                    }

                    final SmackDebugger debugger = connectionInternal.smackDebugger;
                    if (debugger != null) {
                        if (outgoingStreamForDebugger == null) {
                            outgoingStreamForDebugger = new StringBuilder();
                        }
                        outgoingStreamForDebugger.append(nextCharSequence);

                        if (isLastPartOfElement) {
                            outputDebugXmlPrinter.append(outgoingStreamForDebugger);
                            debugger.onOutgoingElementCompleted();
                            outgoingStreamForDebugger = null;
                        }
                    }
                } else {
                    currentlyOutgoingTopLevelStreamElement = connectionInternal.pollNextOutgoingElement();
                    if (currentlyOutgoingTopLevelStreamElement == null) {
                        // There are no further outgoing elements. Usually this means that everything was written. But
                        // it is possible that we assumed that more data is available, when there was none. This is,
                        // for example, the case if the connection is shut down concurrently. In this case, the
                        // gathered outgoing data may not have been written, and the filters may hold back data, as we
                        // announced that more data is available. Hence perform another round, in which no more data
                        // is announced.
                        boolean outgoingDataPending = !networkOutgoingBuffers.isEmpty() || moreDataAnnouncedToFilters;
                        if (outgoingDataPending && !noFurtherOutgoingElement) {
                            noFurtherOutgoingElement = true;
                            pendingOutputFilterData |= moreDataAnnouncedToFilters;
                            continue;
                        }

                        // There is nothing more to write.
                        break;
                    }
                    noFurtherOutgoingElement = false;

                    if (currentlyOutgoingTopLevelStreamElement instanceof AbstractStreamClose) {
                        outgoingStreamClosed = true;
                    }
                    if (currentlyOutgoingTopLevelStreamElement instanceof Stanza) {
                        Stanza currentlyOutgoingStanza = (Stanza) currentlyOutgoingTopLevelStreamElement;
                        Jid currentDestinationAddress = currentlyOutgoingStanza.getTo();
                        destinationAddressChanged = !JidUtil.equals(lastDestinationAddress, currentDestinationAddress);
                        lastDestinationAddress = currentDestinationAddress;
                    }
                    CharSequence nextCharSequence = currentlyOutgoingTopLevelStreamElement.toXML(StreamOpen.CLIENT_NAMESPACE);
                    if (nextCharSequence instanceof XmlStringBuilder) {
                        XmlStringBuilder xmlStringBuilder = (XmlStringBuilder) nextCharSequence;
                        XmlEnvironment outgoingStreamXmlEnvironment = connectionInternal.getOutgoingStreamXmlEnvironment();
                        outgoingCharSequenceIterator = xmlStringBuilder.toList(outgoingStreamXmlEnvironment).iterator();
                    } else {
                        outgoingCharSequenceIterator = Collections.singletonList(nextCharSequence).iterator();
                    }
                    assert outgoingCharSequenceIterator != null;
                }
            }

            pendingOutputFilterData = newPendingOutputFilterData;
            if (!pendingWriteInterestAfterRead && pendingOutputFilterData) {
                newInterestedOps |= SelectionKey.OP_WRITE;
            }

            readLoop: while (!incomingChannelClosed) {
                // Prevent one callback from dominating the reactor thread. Break out of the read-loop if we have
                // read a certain amount.
                if (callbackBytesRead > CALLBACK_MAX_BYTES_READ) {
                    callbackPreemtBecauseBytesRead++;
                    break;
                }

                int bytesRead;
                ((java.nio.Buffer) incomingBuffer).clear();
                try {
                    bytesRead = selectedSocketChannel.read(incomingBuffer);
                } catch (IOException e) {
                    handleReadWriteIoException(e, selectedSocketChannel, selectedSelectionKey);
                    return;
                }

                if (bytesRead < 0) {
                    // According to the socket channel javadoc section about "asynchronous reads" a socket channel's
                    // read() may return -1 if the input side of a socket is shut down, i.e., the server closed the
                    // TCP connection.
                    if (incomingStreamClosed || outgoingStreamClosed) {
                        // This is expected if the XMPP stream is, or is about to be, closed. Note that we must not
                        // simply return here, as there may be still something to write, for example our closing
                        // stream element if it was the server who closed the stream.
                        LOGGER.finer("NIO read() returned " + bytesRead + " for " + this
                                        + " after the XMPP stream was closed");
                        incomingChannelClosed = true;
                        newInterestedOps &= ~SelectionKey.OP_READ;
                        break;
                    }

                    // The server closed the TCP connection without closing the XMPP stream.
                    IOException exception = new EOFException(
                                    "The TCP connection was closed by the remote host, without closing the XMPP stream first");
                    connectionInternal.notifyConnectionError(exception);
                    return;
                }

                if (!pendingInputFilterData) {
                    if (bytesRead == 0) {
                        // Nothing more to read.
                        break;
                    }
                } else {
                    pendingInputFilterData = false;
                }

                if (pendingWriteInterestAfterRead) {
                    // We have successfully read something and someone announced a write interest after a read. It is
                    // now possible that a filter is now also able to write additional data (for example SSLEngine).
                    pendingWriteInterestAfterRead = false;
                    newInterestedOps |= SelectionKey.OP_WRITE;
                }

                if (bytesRead > 0) {
                    callbackBytesRead += bytesRead;
                    this.connectionInternal.notifyDataReceived();
                }

                ByteBuffer filteredIncomingBuffer = incomingBuffer;
                for (ListIterator<XmppInputOutputFilter> it = connectionInternal.getXmppInputOutputFilterEndIterator(); it.hasPrevious();) {
                    ((java.nio.Buffer) filteredIncomingBuffer).flip();

                    ByteBuffer newFilteredIncomingBuffer;
                    try {
                        newFilteredIncomingBuffer = it.previous().input(filteredIncomingBuffer);
                    } catch (IOException e) {
                        connectionInternal.notifyConnectionError(e);
                        return;
                    }
                    if (newFilteredIncomingBuffer == null) {
                        break readLoop;
                    }
                    filteredIncomingBuffer = newFilteredIncomingBuffer;
                }

                ((java.nio.Buffer) filteredIncomingBuffer).flip();
                final int bytesReadAfterFilter = filteredIncomingBuffer.remaining();

                totalBytesReadAfterFilter += bytesReadAfterFilter;

                try {
                    writeToSplitter(filteredIncomingBuffer);
                } catch (IOException e) {
                    connectionInternal.notifyConnectionError(e);
                    return;
                }
            }

            // Publish whether this callback requests the write interest for the final check below, which another
            // callback may be about to perform. This has to happen after the read loop, as it may add the write
            // interest as well.
            writeInterestRequestedByCallback = (newInterestedOps & SelectionKey.OP_WRITE) != 0;
        } catch (RuntimeException e) {
            // This callback is invoked by a reactor thread, which is shared by multiple connections, hence the
            // exception must not propagate. The state of the stream is undefined at this point, so there is no way
            // to carry on: report a connection error, which closes the connection. The error is reported while the
            // lock of this callback is held, like the other connection errors of this callback, so that the callback
            // is not finished before its error was handled. Note that we deliberately do not set the interest ops of
            // the selection key again, as the next callback may throw as well.
            LOGGER.log(Level.WARNING, "Runtime exception in the channel selected callback of " + this, e);
            connectionInternal.notifyConnectionError(e);
            return;
        } catch (Error e) {
            // The same applies to an error, for example an AssertionError: it would terminate the reactor thread, and
            // this connection would never be selected again, as the interest ops of its selection key stay cleared.
            // A connection error has to be an exception, hence the error is wrapped.
            LOGGER.log(Level.SEVERE, "Error in the channel selected callback of " + this, e);
            connectionInternal.notifyConnectionError(new IllegalStateException(
                            "The channel selected callback of " + this + " failed with " + e, e));
            return;
        } finally {
            totalBytesWritten += callbackBytesWritten;
            totalBytesRead += callbackBytesRead;

            channelSelectedCallbackLock.unlock();
        }

        if (!selectedSelectionKey.isValid()) {
            // The connection was closed while this callback was performed. There is nothing left to do for it: the
            // interest ops of a cancelled selection key can not be set, and the outgoing elements, which are checked
            // below, would already be the ones of the next connection.
            return;
        }

        // Indicate that there is no reactor thread racing towards handling this selection key. Note that we use the
        // selection key this callback was invoked with, and not the one of the field, here and below. The connection
        // may have been closed during this callback, in which case the field is null, or may even already belong to a
        // new connection.
        final SelectionKeyAttachment selectionKeyAttachment = (SelectionKeyAttachment) selectedSelectionKey.attachment();
        if (selectionKeyAttachment != null) {
            selectionKeyAttachment.resetReactorThreadRacing();
        }

        // Check for outgoing elements again to prevent lost wakeups caused by elements which became available before
        // we called resetReactorThreadRacing() a few lines above. The same applies to a TLS handshake which has to be
        // initiated.
        if (isWriteInterestRequired()) {
            setWriteInterestAfterChannelSelectedCallback.increment();
            newInterestedOps |= SelectionKey.OP_WRITE;
        }

        connectionInternal.setInterestOps(selectedSelectionKey, newInterestedOps);

        if ((newInterestedOps & SelectionKey.OP_WRITE) != 0) {
            return;
        }

        // Check for outgoing elements one last time. An element may have become available after the check above. In
        // this case, the thread which made the element available already requested the write interest, as no reactor
        // thread was racing any more. But if it did so before we set the interest ops right above, then we just
        // revoked the write interest, and the element would not be sent until the channel is selected for another
        // reason. An element which becomes available from now on is not affected, as its request for the write
        // interest is processed after ours.
        // Likewise, another thread may have performed a whole callback in the meantime, which requested the write
        // interest for data which is no longer an outgoing element of the connection, because the transport or its
        // filters hold it. We just revoked this request as well, which is why every callback publishes whether it
        // requested the write interest. If a callback publishes this from now on, then its request is processed after
        // ours.
        if (isWriteInterestRequired() || writeInterestRequestedByCallback) {
            setWriteInterestAfterChannelSelectedCallback.increment();
            connectionInternal.setInterestOps(selectedSelectionKey, newInterestedOps | SelectionKey.OP_WRITE);
        }
    }

    /**
     * Check if the channel selected callback has to be performed again, even if the channel does not become readable,
     * because there is something to do with regard to the outgoing direction of the connection.
     *
     * @return <code>true</code> if the write interest is required.
     */
    private boolean isWriteInterestRequired() {
        return connectionInternal.hasPendingOutgoingElements() || isTlsHandshakeToBeInitiated();
    }

    private boolean isTlsHandshakeToBeInitiated() {
        final TlsState tlsState = this.tlsState;
        return tlsState != null && tlsState.handshakeStatus == TlsHandshakeStatus.initial;
    }

    /**
     * Initiate the TLS handshake, if the thread which establishes TLS requested this by publishing the TLS state, see
     * {@link EstablishTlsState}. This is done by the channel selected callback, as it requires the lock of the
     * callback, for which the requesting thread must not wait.
     */
    private void initiateTlsHandshakeIfRequired() {
        assert channelSelectedCallbackLock.isHeldByCurrentThread();

        final TlsState tlsState = this.tlsState;
        if (tlsState == null || tlsState.handshakeStatus != TlsHandshakeStatus.initial) {
            return;
        }

        try {
            // The beginHandshake() is possibly not really required here, but it does not hurt either.
            tlsState.engine.beginHandshake();
        } catch (SSLException e) {
            // This marks the handshake as failed and notifies the thread which waits for the handshake to finish.
            tlsState.handleSslException(e);
            return;
        }
        tlsState.handshakeStatus = TlsHandshakeStatus.initiated;

        // Everything that was received before TLS must be discarded, see RFC 6120 § 5.4.3.3. This includes an incomplete
        // element, which would otherwise be completed by the first data received via TLS.
        createSplitters();

        // Make the callback invoke the filters, even though there is no outgoing data. The TLS state, which is a
        // filter, then produces the first message of the handshake.
        pendingOutputFilterData = true;
    }

    /**
     * Handle an I/O exception which was thrown when the channel selected callback read from, or wrote to, the channel
     * it was invoked with.
     *
     * @param e the I/O exception.
     * @param selectedSocketChannel the channel the callback was invoked with.
     * @param selectedSelectionKey the selection key the callback was invoked with.
     */
    private void handleReadWriteIoException(IOException e, SocketChannel selectedSocketChannel,
                    SelectionKey selectedSelectionKey) {
        if (e instanceof ClosedChannelException && !selectedSocketChannel.isOpen()) {
            // The connection is already closed.
            return;
        }

        if (incomingStreamClosed) {
            // The server closed its XMPP stream, hence it may also have closed the TCP connection. We are about to
            // disconnect, so this is not a connection error. But there is no point in using the TCP connection any
            // longer, and the connection must not wait for elements, like our closing stream element, to be sent.
            // Note that we only close the channel this callback was invoked with, and that the fields which refer to
            // the TCP connection are left as they are: they are reset when the connection is shut down, by a thread
            // which holds the monitor of the connection. Resetting them here would pull the rug out from under a
            // thread which is still establishing the connection, and they may even already refer to the next
            // connection.
            LOGGER.log(Level.FINE, "I/O exception after the server closed the XMPP stream of " + this
                            + ", closing the TCP connection", e);
            cancelAndClose(selectedSelectionKey, selectedSocketChannel);
            connectionInternal.onConnectionLostAfterStreamClosed(e);
            return;
        }

       connectionInternal.notifyConnectionError(e);
    }

    /**
     * This is the interface between the "lookup remote connection endpoints" state and the "establish TCP connection"
     * state. The field is indirectly populated by {@link XmppTcpNioTransport#lookupConnectionEndpoints()} and consumed
     * by {@link ConnectionAttemptState}.
     */
    DiscoveredTcpEndpoints discoveredTcpEndpoints;

    final class XmppTcpNioTransport extends XmppClientToServerTransport {

        XmppTcpNioTransport(ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(connectionInternal);
        }

        @Override
        public StreamOpenAndCloseFactory getStreamOpenAndCloseFactory() {
            return new StreamOpenAndCloseFactory() {
                @Override
                public StreamOpen createStreamOpen(DomainBareJid to, CharSequence from, String id, String lang) {
                    String xmlLang = connectionInternal.connection.getConfiguration().getXmlLang();
                    StreamOpen streamOpen = new StreamOpen(to, from, id, xmlLang, StreamOpen.StreamContentNamespace.client);
                    return streamOpen;
                }
                @Override
                public StreamClose createStreamClose() {
                    return StreamClose.INSTANCE;
                }
            };
        }

        @Override
        protected void resetDiscoveredConnectionEndpoints() {
            discoveredTcpEndpoints = null;
        }

        @Override
        public boolean hasUseableConnectionEndpoints() {
            return discoveredTcpEndpoints != null;
        }

        @Override
        protected List<SmackFuture<LookupConnectionEndpointsResult, Exception>> lookupConnectionEndpoints() {
            // Assert that there are no stale discovered endpoints prior performing the lookup.
            assert discoveredTcpEndpoints == null;

            List<SmackFuture<LookupConnectionEndpointsResult, Exception>> futures = new ArrayList<>(2);

            InternalSmackFuture<LookupConnectionEndpointsResult, Exception> tcpEndpointsLookupFuture = new InternalSmackFuture<>();
            connectionInternal.asyncGo(() -> {
                Result<Rfc6120TcpRemoteConnectionEndpoint> result = RemoteXmppTcpConnectionEndpoints.lookup(
                                connectionInternal.connection.getConfiguration());

                LookupConnectionEndpointsResult endpointsResult;
                if (result.discoveredRemoteConnectionEndpoints.isEmpty()) {
                    endpointsResult = new TcpEndpointDiscoveryFailed(result.lookupFailures);
                } else {
                    endpointsResult = new DiscoveredTcpEndpoints(result);
                }
                tcpEndpointsLookupFuture.setResult(endpointsResult);
            });
            futures.add(tcpEndpointsLookupFuture);

            if (moduleDescriptor.isDirectTlsEnabled()) {
                // TODO: Implement this.
                throw new IllegalArgumentException("DirectTLS is not implemented yet");
            }

            return futures;
        }

        @Override
        protected void loadConnectionEndpoints(LookupConnectionEndpointsSuccess lookupConnectionEndpointsSuccess) {
            // The API contract stats that we will be given the instance we handed out with lookupConnectionEndpoints,
            // which must be of type DiscoveredTcpEndpoints here. Hence, if we can not cast it, then there is an internal
            // Smack error.
            discoveredTcpEndpoints = (DiscoveredTcpEndpoints) lookupConnectionEndpointsSuccess;
        }

        @Override
        protected void afterFiltersClosed() {
            pendingInputFilterData = pendingOutputFilterData = true;
            afterOutgoingElementsQueueModified();
        }

        @Override
        protected void disconnect() {
            XmppTcpTransportModule.this.closeSocketAndCleanup();
        }

        @Override
        protected boolean isStillProcessingPreviousConnection() {
            // The lock is held for as long as a channel selected callback is performed. This includes the time the
            // performing thread waits for the monitor of the connection, in order to report a connection error, and
            // the time it waits for the stanza listeners. Note that this is merely a snapshot, which tells the
            // connection whether it should keep waiting before it connects. What guarantees that the state of the
            // stream is not reset while a callback is performed is that resetStreamState() acquires the lock.
            // The calling thread does not count: if it performs the callback itself, for example because a stanza
            // filter connects the connection, then waiting would not change anything, and resetStreamState() lets
            // the attempt to connect fail.
            return channelSelectedCallbackLock.isLocked() && !channelSelectedCallbackLock.isHeldByCurrentThread();
        }

        @Override
        protected void notifyAboutNewOutgoingElements() {
            afterOutgoingElementsQueueModified();
        }

        @Override
        protected boolean supportsInputOutputFilters() {
            return true;
        }

        @Override
        public SSLSession getSslSession() {
            TlsState tlsState = XmppTcpTransportModule.this.tlsState;
            if (tlsState == null) {
                return null;
            }

            return tlsState.engine.getSession();
        }

        @Override
        protected byte[] exportTlsKeyingMaterial(String label, byte[] context, int length) {
            final TlsState tlsState = XmppTcpTransportModule.this.tlsState;
            if (tlsState == null) {
                return null;
            }
            return TlsKeyingMaterial.export(tlsState.engine, label, context, length);
        }

        @Override
        public boolean isTransportSecured() {
            final TlsState tlsState = XmppTcpTransportModule.this.tlsState;
            return tlsState != null && tlsState.serverVerified;
        }

        @Override
        public XmppTcpTransportModule.Stats getStats() {
            return XmppTcpTransportModule.this.getStats();
        }

        final class DiscoveredTcpEndpoints implements LookupConnectionEndpointsSuccess {
            final RemoteXmppTcpConnectionEndpoints.Result<Rfc6120TcpRemoteConnectionEndpoint> result;
            DiscoveredTcpEndpoints(RemoteXmppTcpConnectionEndpoints.Result<Rfc6120TcpRemoteConnectionEndpoint> result) {
                this.result = result;
            }
        }

        final class TcpEndpointDiscoveryFailed implements LookupConnectionEndpointsFailed {
            final List<RemoteConnectionEndpointLookupFailure> lookupFailures;

            TcpEndpointDiscoveryFailed(List<RemoteConnectionEndpointLookupFailure> lookupFailures) {
                assert lookupFailures != null;
                this.lookupFailures = Collections.unmodifiableList(lookupFailures);
            }

            @Override
            public String toString() {
                if (lookupFailures.isEmpty()) {
                    // For example if the DNS name exists, but has neither A nor AAAA resource records.
                    return "The DNS lookup returned no IP address, but did not report a failure either";
                }

                StringBuilder str = new StringBuilder();
                StringUtils.appendTo(lookupFailures, str);
                return str.toString();
            }
        }
    }

    private void afterOutgoingElementsQueueModified() {
        final SelectionKey selectionKey = this.selectionKey;
        if (selectionKey == null) {
            // The connection was closed in the meantime.
            return;
        }

        final SelectionKeyAttachment selectionKeyAttachment = (SelectionKeyAttachment) selectionKey.attachment();
        if (selectionKeyAttachment != null && selectionKeyAttachment.isReactorThreadRacing()) {
            // A reactor thread is already racing to the channel selected callback and will take care of this.
            reactorThreadAlreadyRacing.increment();
            return;
        }

        afterOutgoingElementsQueueModifiedSetInterestOps.increment();

        // Add OP_WRITE to the interested Ops, since we have now new things to write. Note that this may cause
        // multiple reactor threads to race to the channel selected callback in case we perform this right after
        // a select() returned with this selection key in the selected-key set. Hence, we use tryLock() in the
        // channel selected callback to keep the invariant that only exactly one thread is performing the
        // callback.
        // Note that we need to perform setInterestedOps() *without* holding the channelSelectedCallbackLock, as
        // otherwise the reactor thread racing to the channel selected callback may found the lock still locked, which
        // would result in the outgoingElementsQueue not being handled.
        int interestOps = SelectionKey.OP_WRITE;
        if (!incomingChannelClosed) {
            interestOps |= SelectionKey.OP_READ;
        }
        connectionInternal.setInterestOps(selectionKey, interestOps);
    }

    @Override
    protected XmppTcpNioTransport getTransport() {
        return tcpNioTransport;
    }

    static final class EstablishingTcpConnectionStateDescriptor extends StateDescriptor {
        private EstablishingTcpConnectionStateDescriptor() {
            super(XmppTcpTransportModule.EstablishingTcpConnectionState.class);
            addPredeccessor(LookupRemoteConnectionEndpointsStateDescriptor.class);
            addSuccessor(EstablishTlsStateDescriptor.class);
            addSuccessor(ConnectedButUnauthenticatedStateDescriptor.class);
        }

        @Override
        protected XmppTcpTransportModule.EstablishingTcpConnectionState constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            XmppTcpTransportModule tcpTransportModule = connectionInternal.connection.getConnectionModuleFor(XmppTcpTransportModuleDescriptor.class);
            return tcpTransportModule.constructEstablishingTcpConnectionState(this, connectionInternal);
        }
    }

    private EstablishingTcpConnectionState constructEstablishingTcpConnectionState(
                    EstablishingTcpConnectionStateDescriptor stateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new EstablishingTcpConnectionState(stateDescriptor, connectionInternal);
    }

    final class EstablishingTcpConnectionState extends State.AbstractTransport {
        private EstablishingTcpConnectionState(EstablishingTcpConnectionStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(tcpNioTransport, stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws InterruptedException, IOException, SmackException, XMPPException {
            // The fields inetSocketAddress and failedAddresses are handed over from LookupHostAddresses to
            // ConnectingToHost.
            ConnectionAttemptState connectionAttemptState = new ConnectionAttemptState(connectionInternal, discoveredTcpEndpoints,
                    this);
            StateTransitionResult.Failure failure = connectionAttemptState.establishTcpConnection();
            if (failure != null) {
                return failure;
            }

            socketChannel = connectionAttemptState.socketChannel;
            remoteAddress = (InetSocketAddress) socketChannel.socket().getRemoteSocketAddress();

            // Discard what is left of the stream of a previous connection, before the new connection is able to
            // read or write. Note that the socket channel is assigned to the field before, so that it is closed when
            // this state is reset, which also happens if the following throws.
            resetStreamState();

            selectionKey = connectionInternal.registerWithSelector(socketChannel, SelectionKey.OP_READ,
                            XmppTcpTransportModule.this::onChannelSelected);

            connectionInternal.setTransport(tcpNioTransport);

            // TODO: It appears this should be done in a generic way. I'd assume we always
            // have to wait for stream features after the connection was established. If this is true then consider
            // moving this into State.AbstractTransport. But I am not yet 100% positive that this is the case for every
            // transport. Hence, keep it here for now.
            connectionInternal.newStreamOpenWaitForFeaturesSequence("stream features after initial connection");

            return new TcpSocketConnectedResult(remoteAddress);
        }

        @Override
        public void resetState() {
            closeSocketAndCleanup();
        }
    }

    public static final class TcpSocketConnectedResult extends StateTransitionResult.Success {
        private final InetSocketAddress remoteAddress;

        private TcpSocketConnectedResult(InetSocketAddress remoteAddress) {
            super("TCP connection established to " + remoteAddress);
            this.remoteAddress = remoteAddress;
        }

        public InetSocketAddress getRemoteAddress() {
            return remoteAddress;
        }
    }

    public static final class TlsEstablishedResult extends StateTransitionResult.Success {

        private TlsEstablishedResult(SSLEngine sslEngine) {
            super("TLS established: " + sslEngine.getSession());
        }
    }

    static final class EstablishTlsStateDescriptor extends StateDescriptor {
        private EstablishTlsStateDescriptor() {
            super(XmppTcpTransportModule.EstablishTlsState.class, "RFC 6120 § 5");
            addSuccessor(ConnectedButUnauthenticatedStateDescriptor.class);
            declarePrecedenceOver(ConnectedButUnauthenticatedStateDescriptor.class);
        }

        @Override
        protected EstablishTlsState constructState(ModularXmppClientToServerConnectionInternal connectionInternal) {
            XmppTcpTransportModule tcpTransportModule = connectionInternal.connection.getConnectionModuleFor(XmppTcpTransportModuleDescriptor.class);
            return tcpTransportModule.constructEstablishingTlsState(this, connectionInternal);
        }
    }

    private EstablishTlsState constructEstablishingTlsState(
                    EstablishTlsStateDescriptor stateDescriptor,
                    ModularXmppClientToServerConnectionInternal connectionInternal) {
        return new EstablishTlsState(stateDescriptor, connectionInternal);
    }

    private final class EstablishTlsState extends State {
        private EstablishTlsState(EstablishTlsStateDescriptor stateDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(stateDescriptor, connectionInternal);
        }

        @Override
        public StateTransitionResult.TransitionImpossible isTransitionToPossible(WalkStateGraphContext walkStateGraphContext)
                throws SecurityRequiredByClientException, SecurityRequiredByServerException {
            StartTls startTlsFeature = connectionInternal.connection.getFeature(StartTls.class);
            SecurityMode securityMode = connectionInternal.connection.getConfiguration().getSecurityMode();

            switch (securityMode) {
            case required:
            case ifpossible:
                if (startTlsFeature == null) {
                    if (securityMode == SecurityMode.ifpossible) {
                        return new StateTransitionResult.TransitionImpossibleReason("Server does not announce support for TLS and we do not required it");
                    }
                    throw new SecurityRequiredByClientException();
                }
                // Allows transition by returning null.
                return null;
            case disabled:
                if (startTlsFeature != null && startTlsFeature.required()) {
                    throw new SecurityRequiredByServerException();
                }
                return new StateTransitionResult.TransitionImpossibleReason("TLS disabled in client settings and server does not require it");
            default:
                throw new AssertionError("Unknown security mode: " + securityMode);
            }
        }

        @Override
        public StateTransitionResult.AttemptResult transitionInto(WalkStateGraphContext walkStateGraphContext)
                        throws IOException, InterruptedException, SmackException, XMPPException {
            connectionInternal.sendAndWaitForResponse(StartTls.INSTANCE, TlsProceed.class, TlsFailure.class);

            SmackTlsContext smackTlsContext = connectionInternal.getSmackTlsContext();

            // Note that the TLS handshake is not initiated by this thread, but by the thread which performs the next
            // channel selected callback, see initiateTlsHandshakeIfRequired(). Initiating the handshake requires the
            // lock of the callback. And this thread holds the monitor of the connection, hence it must not wait for
            // this lock: a reactor thread which reports a connection error, for example because the server closed the
            // connection right after it sent 'proceed', holds the lock while it waits for the monitor.
            final TlsState newTlsState = new TlsState(smackTlsContext);
            // The TLS state has to be installed as filter before it is published, since the callback initiates the
            // handshake as soon as it sees the TLS state, which makes it invoke the filters.
            connectionInternal.addXmppInputOutputFilter(newTlsState);
            tlsState = newTlsState;
            // Request the write interest, so that the callback is performed.
            afterOutgoingElementsQueueModified();

            try {
                newTlsState.waitForHandshakeFinished();
            } catch (CertificateException e) {
                throw new SmackCertificateException(e);
            }

            connectionInternal.newStreamOpenWaitForFeaturesSequence("stream features after TLS established");

            return new TlsEstablishedResult(newTlsState.engine);
        }

        @Override
        public void resetState() {
            tlsState = null;
        }
    }

    private enum TlsHandshakeStatus {
        initial,
        initiated,
        successful,
        failed,
    }

    private static final Level SSL_ENGINE_DEBUG_LOG_LEVEL = Level.FINEST;

    private static void debugLogSslEngineResult(String operation, SSLEngineResult result) {
        if (!LOGGER.isLoggable(SSL_ENGINE_DEBUG_LOG_LEVEL)) {
            return;
        }

        LOGGER.log(SSL_ENGINE_DEBUG_LOG_LEVEL, "SSLEngineResult of " + operation + "(): " + result);
    }

    private final class TlsState implements XmppInputOutputFilter {

        private static final int MAX_PENDING_OUTPUT_BYTES = 8096;

        private final SmackTlsContext smackTlsContext;
        private final SSLEngine engine;

        /**
         * The status of the TLS handshake. This is volatile as it is also read by threads which do not hold the lock
         * of the channel selected callback.
         */
        private volatile TlsHandshakeStatus handshakeStatus = TlsHandshakeStatus.initial;
        private SSLException handshakeException;

        /**
         * Set once the handshake was successful <b>and</b> it was verified that the certificate of the server was issued
         * for the XMPP service. The connection must not be considered secure earlier.
         */
        private volatile boolean serverVerified;

        private ByteBuffer myNetData;
        private ByteBuffer peerAppData;

        private final List<ByteBuffer> pendingOutputData = new ArrayList<>();
        private int pendingOutputBytes;
        private ByteBuffer pendingInputData;

        private final AtomicInteger pendingDelegatedTasks = new AtomicInteger();

        private long wrapInBytes;
        private long wrapOutBytes;

        private long unwrapInBytes;
        private long unwrapOutBytes;

        private TlsState(SmackTlsContext smackTlsContext) throws IOException {
            this.smackTlsContext = smackTlsContext;

            // Call createSSLEngine()'s variant with two parameters as this allows for TLS session resumption.

            // Note that it is not really clear what the value of peer host should be. It could be A) the XMPP service's
            // domainpart or B) the DNS name of the host we are connecting to (usually the DNS SRV RR target name). While
            // the javadoc of createSSLEngine(String, int) indicates with "Some cipher suites (such as Kerberos) require
            // remote hostname information, in which case peerHost needs to be specified." that A should be used. TLS
            // session resumption may would need or at least benefit from B. Variant A would also be required if the
            // String is used for certificate verification. And it appears at least likely that TLS session resumption
            // would not be hurt by using variant A. Therefore we currently use variant A.
            // TODO: Should we use the ACE representation of the XMPP service domain? Compare with f60e4055ec529f0b8160acedf13275592ab10a4b
            // If yes, then we should probably introduce getXmppServiceDomainAceEncodedIfPossible().
            String peerHost = connectionInternal.connection.getConfiguration().getXMPPServiceDomain().toString();
            engine = smackTlsContext.sslContext.createSSLEngine(peerHost, remoteAddress.getPort());
            engine.setUseClientMode(true);

            SSLSession session = engine.getSession();
            int applicationBufferSize = session.getApplicationBufferSize();
            int packetBufferSize = session.getPacketBufferSize();

            myNetData = ByteBuffer.allocateDirect(packetBufferSize);
            peerAppData = ByteBuffer.allocate(applicationBufferSize);
        }

        @Override
        public OutputResult output(ByteBuffer outputData, boolean isFinalDataOfElement, boolean destinationAddressChanged,
                boolean moreDataAvailable) throws SSLException {
            if (outputData != null) {
                pendingOutputData.add(outputData);
                pendingOutputBytes += outputData.remaining();
                if (moreDataAvailable && pendingOutputBytes < MAX_PENDING_OUTPUT_BYTES) {
                    return OutputResult.NO_OUTPUT;
                }
            }

            ByteBuffer[] outputDataArray = pendingOutputData.toArray(new ByteBuffer[pendingOutputData.size()]);

            ((java.nio.Buffer) myNetData).clear();

            while (true) {
                SSLEngineResult result;
                try {
                    result = engine.wrap(outputDataArray, myNetData);
                } catch (SSLException e) {
                    handleSslException(e);
                    throw e;
                }

                debugLogSslEngineResult("wrap", result);

                SSLEngineResult.Status engineResultStatus = result.getStatus();

                pendingOutputBytes -= result.bytesConsumed();

                if (engineResultStatus == SSLEngineResult.Status.OK) {
                    wrapInBytes += result.bytesConsumed();
                    wrapOutBytes += result.bytesProduced();

                    SSLEngineResult.HandshakeStatus handshakeStatus = handleHandshakeStatus(result);
                    switch (handshakeStatus) {
                        case NEED_UNWRAP:
                            // NEED_UNWRAP means that we need to receive something in order to continue the handshake. The
                            // standard channelSelectedCallback logic will take care of this, as there is eventually always
                            // a interest to read from the socket.
                            break;
                        case NEED_WRAP:
                            // Same as need task: Cycle the reactor.
                        case NEED_TASK:
                            // Note that we also set pendingOutputFilterData in the OutputResult in the NEED_TASK case, as
                            // we also want to retry the wrap() operation above in this case.
                            return new OutputResult(true, myNetData);
                        default:
                            break;
                    }
                }

                switch (engineResultStatus) {
                case OK:
                    // No need to outputData.compact() here, since we do not reuse the buffer.
                    // Clean up the pending output data.
                    pruneBufferList(pendingOutputData);
                    return new OutputResult(!pendingOutputData.isEmpty(), myNetData);
                case CLOSED:
                    pendingOutputData.clear();
                    return OutputResult.NO_OUTPUT;
                case BUFFER_OVERFLOW:
                    LOGGER.warning("SSLEngine status BUFFER_OVERFLOW, this is hopefully uncommon");
                    int outputDataRemaining = outputData != null ? outputData.remaining() : 0;
                    int newCapacity = (int) (1.3 * outputDataRemaining);
                    // If newCapacity would not increase myNetData, then double it.
                    if (newCapacity <= myNetData.capacity()) {
                        newCapacity = 2 * myNetData.capacity();
                    }
                    ByteBuffer newMyNetData = ByteBuffer.allocateDirect(newCapacity);
                    ((java.nio.Buffer) myNetData).flip();
                    newMyNetData.put(myNetData);
                    myNetData = newMyNetData;
                    continue;
                case BUFFER_UNDERFLOW:
                    throw new IllegalStateException(
                            "Buffer underflow as result of SSLEngine.wrap() should never happen");
                }
            }
        }

        @SuppressWarnings("ReferenceEquality")
        @Override
        public ByteBuffer input(ByteBuffer inputData) throws SSLException {
            ByteBuffer accumulatedData;
            if (pendingInputData == null) {
                accumulatedData = inputData;
            } else {
                assert pendingInputData != inputData;

                int accumulatedDataBytes = pendingInputData.remaining() + inputData.remaining();
                accumulatedData = ByteBuffer.allocate(accumulatedDataBytes);
                accumulatedData.put(pendingInputData)
                               .put(inputData);
                ((java.nio.Buffer) accumulatedData).flip();
                pendingInputData = null;
            }

            ((java.nio.Buffer) peerAppData).clear();

            while (true) {
                SSLEngineResult result;
                try {
                    result = engine.unwrap(accumulatedData, peerAppData);
                } catch (SSLException e) {
                    handleSslException(e);
                    throw e;
                }

                debugLogSslEngineResult("unwrap", result);

                SSLEngineResult.Status engineResultStatus = result.getStatus();

                if (engineResultStatus == SSLEngineResult.Status.OK) {
                    unwrapInBytes += result.bytesConsumed();
                    unwrapOutBytes += result.bytesProduced();

                    SSLEngineResult.HandshakeStatus handshakeStatus = handleHandshakeStatus(result);
                    switch (handshakeStatus) {
                    case NEED_TASK:
                        // A delegated task is asynchronously running. Take care of the remaining accumulatedData.
                        addAsPendingInputData(accumulatedData);
                        // Return here, as the async task created by handleHandshakeStatus will continue calling the
                        // channelSelectedCallback.
                        return unwrappedDataOrNull();
                    case NEED_UNWRAP:
                        continue;
                    case NEED_WRAP:
                        // NEED_WRAP means that the SSLEngine needs to send data, probably without consuming data.
                        // We exploit here the fact that the channelSelectedCallback is single threaded and that the
                        // input processing is after the output processing.
                        addAsPendingInputData(accumulatedData);
                        // Note that it is ok that we the provided argument for pending input filter data to channel
                        // selected callback is false, as setPendingInputFilterData() will have set the internal state
                        // boolean accordingly.
                        connectionInternal.asyncGo(() -> callChannelSelectedCallback(false, true));
                        // Do not break here, but instead return and let the asynchronously invoked
                        // callChannelSelectedCallback() do its work.
                        return unwrappedDataOrNull();
                    default:
                        break;
                    }
                }

                switch (engineResultStatus) {
                case OK:
                    // SSLEngine's unwrap() may not consume all bytes from the source buffer. If this is the case, then
                    // simply perform another unwrap until accumulatedData has no remaining bytes.
                    if (accumulatedData.hasRemaining()) {
                        continue;
                    }
                    return peerAppData;
                case CLOSED:
                    return unwrappedDataOrNull();
                case BUFFER_UNDERFLOW:
                    // There were not enough source bytes available to make a complete packet. Let it in
                    // pendingInputData. Note that we do not resize SSLEngine's source buffer - inputData in our case -
                    // as it is not possible.
                    addAsPendingInputData(accumulatedData);
                    return unwrappedDataOrNull();
                case BUFFER_OVERFLOW:
                    int applicationBufferSize = engine.getSession().getApplicationBufferSize();
                    assert peerAppData.remaining() < applicationBufferSize;
                    // Provide more space, without losing what was unwrapped so far.
                    ByteBuffer newPeerAppData = ByteBuffer.allocate(peerAppData.position() + applicationBufferSize);
                    ((java.nio.Buffer) peerAppData).flip();
                    newPeerAppData.put(peerAppData);
                    peerAppData = newPeerAppData;
                    continue;
                }
            }
        }

        /**
         * Get the data which was unwrapped by the current invocation of {@link #input(ByteBuffer)} so far. The input
         * may consist of multiple TLS records, of which the last one may be incomplete, or may require the handshake
         * to continue. The data of the records which were unwrapped before must not get lost in this case.
         *
         * @return the unwrapped data, or <code>null</code> if there is none.
         */
        private ByteBuffer unwrappedDataOrNull() {
            if (peerAppData.position() == 0) {
                return null;
            }
            return peerAppData;
        }

        private void addAsPendingInputData(ByteBuffer byteBuffer) {
            // Note that we can not simply write
            // pendingInputData = byteBuffer;
            // we have to copy the provided byte buffer, because it is possible that this byteBuffer is re-used by some
            // higher layer. That is, here 'byteBuffer' is typically 'incomingBuffer', which is a direct buffer only
            // allocated once per connection for performance reasons and hence re-used for read() calls.
            pendingInputData = ByteBuffer.allocate(byteBuffer.remaining());
            pendingInputData.put(byteBuffer);
            ((java.nio.Buffer) pendingInputData).flip();

            pendingInputFilterData = pendingInputData.hasRemaining();
        }

        private SSLEngineResult.HandshakeStatus handleHandshakeStatus(SSLEngineResult sslEngineResult) {
            SSLEngineResult.HandshakeStatus handshakeStatus = sslEngineResult.getHandshakeStatus();
            switch (handshakeStatus) {
            case NEED_TASK:
                while (true) {
                    final Runnable delegatedTask = engine.getDelegatedTask();
                    if (delegatedTask == null) {
                        break;
                    }
                    sslEngineDelegatedTasks++;
                    int currentPendingDelegatedTasks = pendingDelegatedTasks.incrementAndGet();
                    if (currentPendingDelegatedTasks > maxPendingSslEngineDelegatedTasks) {
                        maxPendingSslEngineDelegatedTasks = currentPendingDelegatedTasks;
                    }

                    Runnable wrappedDelegatedTask = () -> {
                        delegatedTask.run();
                        int wrappedCurrentPendingDelegatedTasks = pendingDelegatedTasks.decrementAndGet();
                        if (wrappedCurrentPendingDelegatedTasks == 0) {
                            callChannelSelectedCallback(true, true);
                        }
                    };
                    connectionInternal.asyncGo(wrappedDelegatedTask);
                }
                break;
            case FINISHED:
                onHandshakeFinished();
                break;
            default:
                break;
            }

            SSLEngineResult.HandshakeStatus afterHandshakeStatus = engine.getHandshakeStatus();
            return afterHandshakeStatus;
        }

        private void handleSslException(SSLException e) {
            handshakeException = e;
            handshakeStatus = TlsHandshakeStatus.failed;
            connectionInternal.notifyWaitingThreads();
        }

        private void onHandshakeFinished() {
            handshakeStatus = TlsHandshakeStatus.successful;
            connectionInternal.notifyWaitingThreads();
        }

        private boolean isHandshakeFinished() {
            return handshakeStatus == TlsHandshakeStatus.successful || handshakeStatus == TlsHandshakeStatus.failed;
        }

        private void waitForHandshakeFinished() throws InterruptedException, CertificateException, SSLException, SmackWrappedException, NoResponseException {
            connectionInternal.waitForConditionOrThrowConnectionException(() -> isHandshakeFinished(), "TLS handshake to finish");

            if (handshakeStatus == TlsHandshakeStatus.failed) {
                throw handshakeException;
            }

            assert handshakeStatus == TlsHandshakeStatus.successful;

            if (smackTlsContext.daneVerifier != null) {
                smackTlsContext.daneVerifier.finish(engine.getSession());
            }

            // The SSLEngine only establishes that the certificate of the server is trusted, but not that it was issued for
            // the XMPP service we want to connect to.
            TlsHostnameVerification.verify(connectionInternal.connection.getConfiguration(), engine.getSession());

            serverVerified = true;
        }

        @Override
        public Object getStats() {
            return new TlsStateStats(this);
        }

        @Override
        public void closeInputOutput() {
            engine.closeOutbound();
            try {
                engine.closeInbound();
            } catch (SSLException e) {
                LOGGER.log(Level.FINEST,
                        "SSLException when closing inbound TLS session. This can likely be ignored if a possible truncation attack is suggested."
                        + " You may want to ask your XMPP server vendor to implement a clean TLS session shutdown sending close_notify after </stream>",
                        e);
            }
        }

        @Override
        public void waitUntilInputOutputClosed() throws IOException, CertificateException, InterruptedException, SmackWrappedException, NoResponseException {
            waitForHandshakeFinished();
        }

        @Override
        public String getFilterName() {
            return "TLS (" + engine + ')';
        }
    }

    public static final class TlsStateStats {
        public final long wrapInBytes;
        public final long wrapOutBytes;
        public final double wrapRatio;

        public final long unwrapInBytes;
        public final long unwrapOutBytes;
        public final double unwrapRatio;

        private TlsStateStats(TlsState tlsState) {
            wrapOutBytes = tlsState.wrapOutBytes;
            wrapInBytes = tlsState.wrapInBytes;
            wrapRatio = (double) wrapOutBytes / wrapInBytes;

            unwrapOutBytes = tlsState.unwrapOutBytes;
            unwrapInBytes = tlsState.unwrapInBytes;
            unwrapRatio = (double) unwrapInBytes / unwrapOutBytes;
        }

        private transient String toStringCache;

        @Override
        public String toString() {
            if (toStringCache != null) {
                return toStringCache;
            }

            toStringCache =
                      "wrap-in-bytes: " + wrapInBytes + '\n'
                    + "wrap-out-bytes: " + wrapOutBytes + '\n'
                    + "wrap-ratio: " + wrapRatio + '\n'
                    + "unwrap-in-bytes: " + unwrapInBytes + '\n'
                    + "unwrap-out-bytes: " + unwrapOutBytes + '\n'
                    + "unwrap-ratio: " + unwrapRatio + '\n'
                    ;

            return toStringCache;
        }
    }

    void callChannelSelectedCallback(boolean setPendingInputFilterData, boolean setPendingOutputFilterData) {
        final SocketChannel channel = socketChannel;
        final SelectionKey key = selectionKey;
        if (channel == null || key == null) {
            LOGGER.info("Not calling channel selected callback because the connection was eventually disconnected");
            return;
        }
        if (!key.isValid()) {
            // The connection was closed in the meantime, see also onChannelSelected().
            return;
        }

        channelSelectedCallbackLock.lock();
        try {
            if (!key.isValid()) {
                // The connection was closed right after the selection key was checked above. The flags below may
                // already belong to a new connection, hence we must not touch them.
                return;
            }

            // Note that it is important that we send the pending(Input|Output)FilterData flags while holding the lock.
            if (setPendingInputFilterData) {
                pendingInputFilterData = true;
            }
            if (setPendingOutputFilterData) {
                pendingOutputFilterData = true;
            }

            onChannelSelected(channel, key);
        } finally {
            channelSelectedCallbackLock.unlock();
        }

        // A reactor thread which selected the channel while this thread held the lock found the lock held and
        // returned, after the reactor had cleared the interest ops of the selection key. It relies on the callback
        // which holds the lock to set the interest ops again, which a callback does after it released the lock. But
        // the callback above was performed while this thread already held the lock, hence it set the interest ops
        // before this thread released the lock. Without the callback below, nothing would be read or written any
        // more: the rejected reactor thread left the selection key marked as being raced to, hence the requests of
        // other threads for the write interest are dropped, see afterOutgoingElementsQueueModified(). Only another
        // callback would end this. The callback below acquires the lock on its own, hence it sets the interest ops
        // after it released the lock. If another thread holds the lock by now, then that thread sets them once it
        // released the lock.
        onChannelSelected(channel, key);
    }

    /**
     * Close the TCP connection of the current connection and reset the fields which refer to it. This must only be
     * invoked by a thread which holds the monitor of the connection.
     */
    private void closeSocketAndCleanup() {
        assert Thread.holdsLock(connectionInternal.connection);

        cancelAndClose(selectionKey, socketChannel);

        selectionKey = null;
        socketChannel = null;
        remoteAddress = null;
    }

    private static void cancelAndClose(SelectionKey selectionKey, SocketChannel socketChannel) {
        if (selectionKey != null) {
            selectionKey.cancel();
        }
        if (socketChannel != null) {
            try {
                socketChannel.close();
            } catch (IOException e) {
                LOGGER.log(Level.FINE, "Closing the socket channel failed", e);
            }
        }
    }

    private static List<? extends Buffer> pruneBufferList(Collection<? extends Buffer> buffers) {
        return CollectionUtil.removeUntil(buffers, b -> b.hasRemaining());
    }

    public XmppTcpTransportModule.Stats getStats() {
        return new Stats(this);
    }

    public static final class Stats extends XmppClientToServerTransport.Stats {
        public final long totalBytesWritten;
        public final long totalBytesWrittenBeforeFilter;
        public final double writeRatio;
        public final long networkWriteCalls;

        public final long totalBytesRead;
        public final long totalBytesReadAfterFilter;
        public final double readRatio;

        public final long handledChannelSelectedCallbacks;
        public final long setWriteInterestAfterChannelSelectedCallback;
        public final long reactorThreadAlreadyRacing;
        public final long afterOutgoingElementsQueueModifiedSetInterestOps;
        public final long rejectedChannelSelectedCallbacks;
        public final long totalCallbackRequests;
        public final long callbackPreemtBecauseBytesWritten;
        public final long callbackPreemtBecauseBytesRead;
        public final int sslEngineDelegatedTasks;
        public final int maxPendingSslEngineDelegatedTasks;

        private Stats(XmppTcpTransportModule connection) {
            totalBytesWritten = connection.totalBytesWritten;
            totalBytesWrittenBeforeFilter = connection.totalBytesWrittenBeforeFilter;
            writeRatio = (double) totalBytesWritten / totalBytesWrittenBeforeFilter;
            networkWriteCalls = connection.networkWriteCalls;

            totalBytesReadAfterFilter = connection.totalBytesReadAfterFilter;
            totalBytesRead = connection.totalBytesRead;
            readRatio = (double) totalBytesRead / totalBytesReadAfterFilter;

            handledChannelSelectedCallbacks = connection.handledChannelSelectedCallbacks;
            setWriteInterestAfterChannelSelectedCallback = connection.setWriteInterestAfterChannelSelectedCallback.sum();
            reactorThreadAlreadyRacing = connection.reactorThreadAlreadyRacing.sum();
            afterOutgoingElementsQueueModifiedSetInterestOps = connection.afterOutgoingElementsQueueModifiedSetInterestOps
                    .sum();
            rejectedChannelSelectedCallbacks = connection.rejectedChannelSelectedCallbacks.sum();

            totalCallbackRequests = handledChannelSelectedCallbacks + rejectedChannelSelectedCallbacks;

            callbackPreemtBecauseBytesRead = connection.callbackPreemtBecauseBytesRead;
            callbackPreemtBecauseBytesWritten = connection.callbackPreemtBecauseBytesWritten;

            sslEngineDelegatedTasks = connection.sslEngineDelegatedTasks;
            maxPendingSslEngineDelegatedTasks = connection.maxPendingSslEngineDelegatedTasks;
        }

        private transient String toStringCache;

        @Override
        public String toString() {
            if (toStringCache != null) {
                return toStringCache;
            }

            toStringCache =
              "Total bytes\n"
            + "recv: " + totalBytesRead + '\n'
            + "send: " + totalBytesWritten + '\n'
            + "recv-aft-filter: " + totalBytesReadAfterFilter + '\n'
            + "send-bef-filter: " + totalBytesWrittenBeforeFilter + '\n'
            + "read-ratio: " + readRatio + '\n'
            + "write-ratio: " + writeRatio + '\n'
            + "Events\n"
            + "network-write-calls: " + networkWriteCalls + '\n'
            + "total-callback-requests: " + totalCallbackRequests + '\n'
            + "handled-channel-selected-callbacks: " + handledChannelSelectedCallbacks + '\n'
            + "rejected-channel-selected-callbacks: " + rejectedChannelSelectedCallbacks + '\n'
            + "set-write-interest-after-callback: " + setWriteInterestAfterChannelSelectedCallback + '\n'
            + "reactor-thread-already-racing: " + reactorThreadAlreadyRacing + '\n'
            + "after-queue-modified-set-interest-ops: " + afterOutgoingElementsQueueModifiedSetInterestOps + '\n'
            + "callback-preemt-because-bytes-read: " + callbackPreemtBecauseBytesRead + '\n'
            + "callback-preemt-because-bytes-written: " + callbackPreemtBecauseBytesWritten + '\n'
            + "ssl-engine-delegated-tasks: " + sslEngineDelegatedTasks + '\n'
            + "max-pending-ssl-engine-delegated-tasks: " + maxPendingSslEngineDelegatedTasks + '\n'
            ;

            return toStringCache;
        }
    }
}
