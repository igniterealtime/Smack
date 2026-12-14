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
package org.jivesoftware.smack.tcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.OutgoingQueueFullException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModule;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionModuleDescriptor;
import org.jivesoftware.smack.c2s.internal.ConnectionShutdownHook;
import org.jivesoftware.smack.c2s.internal.ModularXmppClientToServerConnectionInternal;
import org.jivesoftware.smack.c2s.internal.OutgoingElementHook;
import org.jivesoftware.smack.compress.packet.Compressed;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.fsm.StateDescriptor;
import org.jivesoftware.smack.packet.AbstractStreamClose;
import org.jivesoftware.smack.packet.AbstractStreamOpen;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TlsProceed;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;

/**
 * Tests the hooks connection modules can register via the internal connection interface.
 */
public class ModularConnectionHooksTest extends SmackTestSuite {

    private static final long TIMEOUT_MILLIS = 30_000;

    @Test
    public void incomingStanzaHookAndNonzaListenerAreInvokedInOrder() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                write(socket, "<message from='example.org'><body>one</body></message>"
                                + "<compressed xmlns='http://jabber.org/protocol/compress'/>"
                                + "<presence from='example.org'/>"
                                // The hook is also invoked for stanzas which can not be parsed, here because of the
                                // invalid 'from' address.
                                + "<message from='@'><body>unparsable</body></message>");

                waitFor(() -> module.incomingEvents.size() >= 4, "the incoming elements to be processed");
                assertEquals(Arrays.asList("stanza", "nonza", "stanza", "stanza"), module.incomingEvents);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    @Test
    public void priorityElementsAreSentWhileOutgoingQueueIsOnHold() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                Message queuedMessage = StanzaBuilder.buildMessage("queued").setBody("queued").build();
                Presence priorityPresence = StanzaBuilder.buildPresence("priority").build();

                module.holdOutgoingQueue = true;
                connection.sendStanza(queuedMessage);

                module.priorityElements.add(priorityPresence);
                module.notifyAboutNewOutgoingElements();

                // The priority element is sent, even though the outgoing queue is on hold.
                received.waitFor("id='priority'");
                assertFalse(received.contains("id='queued'"));

                module.holdOutgoingQueue = false;
                module.notifyAboutNewOutgoingElements();
                received.waitFor("id='queued'");

                // The hook was notified about the elements in the order in which they were sent. The first element
                // which was handed to the transport was the stream open.
                List<TopLevelStreamElement> handedToTransport = module.getHandedToTransport();
                assertEquals(3, handedToTransport.size());
                assertInstanceOf(AbstractStreamOpen.class, handedToTransport.get(0));
                assertSame(priorityPresence, handedToTransport.get(1));
                assertSame(queuedMessage, handedToTransport.get(2));
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * The elements in the outgoing queue must be sent if a hook stops holding the queue while the transport is about to
     * finish reading from the connection. At this point, the transport already determined that there is nothing to
     * send, but did not yet tell so. The request of the hook to send the elements must not get lost.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void elementsAreSentIfOutgoingQueueIsReleasedWhileTransportFinishesReading() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                module.holdOutgoingQueue = true;
                connection.sendStanza(StanzaBuilder.buildMessage("queued").setBody("queued").build());

                // The transport reads the stanza below. Once it processed the stanza, it checks one last time if
                // there are elements to send. The hook claims that the outgoing queue is still on hold, but it
                // actually stops holding the queue and notifies the connection, like another thread could do at this
                // very moment.
                module.releaseOutgoingQueueAfterNextIncomingStanza = true;
                write(socket, "<message from='example.org'><body>Hi</body></message>");

                received.waitFor("id='queued'");
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A channel selected callback which has nothing to write must not revoke the write interest which was requested by
     * a callback that was performed in the meantime, that is, after the first callback released its lock and before it
     * requested its interest ops. If the callback in between could only write a part of an element, then the rest of
     * the element would not be written until the channel is selected for another reason.
     * <p>
     * Note that this test can not fail if the transport behaves correctly. But it is conceivable that it passes even
     * though the write interest got revoked, if the channel became writable before the server started to read, while
     * the write interest requested by the callback in between was still in effect.
     * </p>
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void writeInterestRequestedByCallbackInBetweenIsNotRevoked() throws Exception {
        // A message which is too large to be written at once, since the server does not read from the socket.
        char[] body = new char[XmppTcpTransportModule.CALLBACK_MAX_BYTES_WRITEN + 1024 * 1024];
        Arrays.fill(body, 'a');
        Message largeMessage = StanzaBuilder.buildMessage("large-message")
                        .setBody(new String(body))
                        .build();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // Use a small receive buffer, which is inherited by the accepted sockets, so that the client's write
            // stalls reliably.
            serverSocket.setReceiveBufferSize(8 * 1024);

            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);
            CompletableFuture<Stanza> sent = new CompletableFuture<>();
            connection.addStanzaSendingListener(sent::complete, StanzaTypeFilter.MESSAGE);

            // Note that this server does not read after it opened the stream.
            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                // The transport reads the stanza below. Once the callback which read it released its lock, and before
                // it requests its interest ops, which do not include the write interest, another callback is
                // performed, like another thread could do at this very moment. This callback starts to write the
                // large message. It can only write a part of it, hence it requests the write interest.
                module.runAfterCallbackOfNextIncomingStanza = () -> {
                    module.priorityElements.add(largeMessage);
                    tcpTransportModule.callChannelSelectedCallback(false, false);
                };
                write(socket, "<message from='example.org'><body>Hi</body></message>");
                assertTrue(module.interestOpsRequestedAfterRun.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
                assertFalse(sent.isDone());

                // The callback in between, and then the first callback, requested their interest ops before the latch
                // was released. The reactor applies those requests in this order. Wait until it applied them.
                // Otherwise a reactor thread could still select the channel with the write interest of the callback in
                // between once the server reads, and this test would pass even if the first callback revoked the write
                // interest. Note that the first callback requests the write interest once more after the latch was
                // released, which the reactor may apply before or after the requests of this test.
                module.awaitRequestedInterestOpsApplied();

                // The rest of the message is written once the server reads.
                XmppTcpTransportModuleTest.startDraining(socket);
                assertSame(largeMessage, sent.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * An error which is thrown by an outgoing element hook has to be reported as connection error, also if the hook
     * is invoked after the channel selected callback released its lock, when the transport checks whether the write
     * interest is required. Otherwise the transport would not request the interest ops of the channel any more, and
     * the connection would stay connected without being read.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorOfOutgoingElementHookIsReportedAsConnectionError() throws Exception {
        AssertionError hookError = new AssertionError("Deliberately thrown by test");

        Exception connectionException = connectionExceptionAfterOutgoingElementHookThrew(hookError);

        // A connection error has to be an exception, hence the error is wrapped.
        assertInstanceOf(IllegalStateException.class, connectionException);
        assertSame(hookError, connectionException.getCause());
    }

    /**
     * Like {@link #errorOfOutgoingElementHookIsReportedAsConnectionError()}, but the hook throws a runtime exception,
     * which is reported as it is.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void runtimeExceptionOfOutgoingElementHookIsReportedAsConnectionError() throws Exception {
        IllegalStateException hookException = new IllegalStateException("Deliberately thrown by test");

        Exception connectionException = connectionExceptionAfterOutgoingElementHookThrew(hookException);

        assertSame(hookException, connectionException);
    }

    /**
     * Let an outgoing element hook throw when the transport checks whether the write interest is required, after the
     * channel selected callback which read a stanza released its lock, and return the exception with which the
     * connection got closed.
     *
     * @param throwable the runtime exception or the error to throw.
     * @return the exception the connection listener was notified about.
     * @throws Exception if an exception occurs.
     */
    private static Exception connectionExceptionAfterOutgoingElementHookThrew(Throwable throwable) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                AtomicBoolean thrownInWriteInterestCheck = new AtomicBoolean();
                module.runAfterCallbackOfNextIncomingStanza = () -> {
                    thrownInWriteInterestCheck.set(HooksModule.isInvokedByWriteInterestCheck());
                    if (throwable instanceof Error) {
                        throw (Error) throwable;
                    }
                    throw (RuntimeException) throwable;
                };
                write(socket, "<message from='example.org'><body>Hi</body></message>");

                Exception connectionException = connectionClosedOnError.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                // The hook threw outside of the part of the callback in which the transport itself reports what is
                // thrown.
                assertTrue(thrownInWriteInterestCheck.get());
                assertFalse(connection.isConnected());
                return connectionException;
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A thread which performs the channel selected callback via callChannelSelectedCallback(), like the thread of a
     * delegated task of the TLS engine does, holds the lock of the callback while it performs the callback. A reactor
     * thread which selects the channel in the meantime finds the lock held and returns, after the reactor cleared the
     * interest ops of the channel. The thread which holds the lock has to set them again once it released the lock.
     * Otherwise nothing is read from the channel any more.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void channelIsReadAfterCallbackWasRejectedWhileCallbackWasCalled() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);
            CompletableFuture<Stanza> received = new CompletableFuture<>();
            connection.addSyncStanzaListener(received::complete, StanzaTypeFilter.MESSAGE);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            Thread callingThread = new Thread(() -> tcpTransportModule.callChannelSelectedCallback(false, false),
                            "ModularConnectionHooksTest Calling Thread");
            callingThread.setDaemon(true);
            try {
                // The thread performs the callback, and blocks at its very end, while it still holds the lock.
                module.threadWhichBlocksInFinalWriteInterestCheck = callingThread;
                callingThread.start();
                assertTrue(module.blockedInFinalWriteInterestCheck.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

                // Let a reactor thread select the channel, which finds the lock held.
                final long rejectedCallbacks = tcpTransportModule.getStats().rejectedChannelSelectedCallbacks;
                write(socket, "<message from='example.org' id='incoming'><body>Hi</body></message>");
                waitFor(() -> tcpTransportModule.getStats().rejectedChannelSelectedCallbacks > rejectedCallbacks,
                                "the reactor thread to find the lock of the callback held");

                module.continueAfterFinalWriteInterestCheck.countDown();
                callingThread.join(TIMEOUT_MILLIS);
                assertFalse(callingThread.isAlive());

                Stanza stanza = received.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                assertEquals("incoming", stanza.getStanzaId());
            } finally {
                module.continueAfterFinalWriteInterestCheck.countDown();
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    @Test
    public void shutdownHookIsInvokedOnDisconnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // Close the stream as soon as the client closes its stream.
                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.start();

                connection.disconnect();
                streamCloser.join();

                assertEquals(1, module.beforeStreamCloseCount);
                assertEquals(1, module.afterDisconnects.size());
                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertFalse(afterDisconnect.instant);
                assertNull(afterDisconnect.cause);
                assertTrue(afterDisconnect.unsentElements.isEmpty());

                // The before stream close hook was invoked before the closing stream element was sent.
                List<TopLevelStreamElement> handedToTransport = module.getHandedToTransport();
                assertInstanceOf(AbstractStreamClose.class, handedToTransport.get(handedToTransport.size() - 1));
                assertEquals(1, module.beforeStreamCloseCountWhenStreamCloseWasHandedToTransport);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * Nothing must be sent after the closing stream element. A priority element which an outgoing element hook
     * provides after the closing stream element was handed to the transport is therefore not handed to the transport.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void noElementIsHandedToTransportAfterClosingStreamElement() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // Close the stream as soon as the client closes its stream.
                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.setDaemon(true);
                streamCloser.start();

                Message lateMessage = StanzaBuilder.buildMessage("late").build();
                module.priorityElementAfterStreamClose = lateMessage;
                connection.disconnect();
                streamCloser.join(TIMEOUT_MILLIS);

                // The hook provided the element after the closing stream element was handed to the transport, and it
                // was not retrieved.
                assertTrue(module.lateElementPendingAtDisconnect);
                List<TopLevelStreamElement> handedToTransport = module.getHandedToTransport();
                assertInstanceOf(AbstractStreamClose.class, handedToTransport.get(handedToTransport.size() - 1));
                assertFalse(handedToTransport.contains(lateMessage));
                assertFalse(received.contains("id='late'"));
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * The closing stream element must be sent even if the outgoing queue is full when the connection is disconnected,
     * and after the elements in the queue, which are sent even though the queue is on hold.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void closingStreamElementIsSentIfOutgoingQueueIsFullAndOnHold() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // Fill the outgoing queue.
                module.holdOutgoingQueue = true;
                int queuedMessages = 0;
                while (true) {
                    Message message = StanzaBuilder.buildMessage("queued-" + queuedMessages).build();
                    try {
                        connection.sendStanzaNonBlocking(message);
                    } catch (OutgoingQueueFullException e) {
                        break;
                    }
                    queuedMessages++;
                }
                assertTrue(queuedMessages > 0);
                final String lastQueuedMessage = "id='queued-" + (queuedMessages - 1) + "'";
                assertFalse(received.contains("id='queued-0'"));

                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.start();

                connection.disconnect();
                streamCloser.join();

                assertTrue(received.contains(lastQueuedMessage));
                assertTrue(received.indexOf(lastQueuedMessage) < received.indexOf("</stream:stream>"));

                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertFalse(afterDisconnect.instant);
                assertTrue(afterDisconnect.unsentElements.isEmpty());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * The unavailable presence which is sent when the connection is disconnected must be sent even if the outgoing
     * queue is full and on hold. Disconnecting must not block in this case, and the presence is sent after the
     * elements in the queue and ahead of the closing stream element.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unavailablePresenceIsSentIfOutgoingQueueIsFullAndOnHold() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // Fill the outgoing queue.
                module.holdOutgoingQueue = true;
                int queuedMessages = 0;
                while (true) {
                    Message message = StanzaBuilder.buildMessage("queued-" + queuedMessages).build();
                    try {
                        connection.sendStanzaNonBlocking(message);
                    } catch (OutgoingQueueFullException e) {
                        break;
                    }
                    queuedMessages++;
                }
                assertTrue(queuedMessages > 0);
                final String lastQueuedMessage = "id='queued-" + (queuedMessages - 1) + "'";
                assertFalse(received.contains("id='queued-0'"));

                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.setDaemon(true);
                streamCloser.start();

                Presence unavailablePresence = StanzaBuilder.buildPresence("unavailable-presence")
                                .ofType(Presence.Type.unavailable)
                                .build();
                FutureTask<Void> disconnect = new FutureTask<>(() -> {
                    connection.disconnect(unavailablePresence);
                    return null;
                });
                // This is a daemon thread, as it would block if the hold of the outgoing queue is not ignored.
                Thread disconnectThread = new Thread(disconnect, "ModularConnectionHooksTest Disconnect");
                disconnectThread.setDaemon(true);
                disconnectThread.start();
                disconnect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                streamCloser.join(TIMEOUT_MILLIS);

                int lastQueuedMessageIndex = received.indexOf(lastQueuedMessage);
                int unavailablePresenceIndex = received.indexOf("id='unavailable-presence'");
                int streamCloseIndex = received.indexOf("</stream:stream>");
                assertTrue(lastQueuedMessageIndex >= 0);
                assertTrue(lastQueuedMessageIndex < unavailablePresenceIndex);
                assertTrue(unavailablePresenceIndex < streamCloseIndex);

                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertFalse(afterDisconnect.instant);
                assertTrue(afterDisconnect.unsentElements.isEmpty());
                assertFalse(connection.isConnected());
            } finally {
                // Note that this also releases a thread which is blocked while it sends the presence.
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * If disconnecting fails because the unavailable presence could not be sent, then the connection is still
     * connected, and a hook which holds the outgoing queue must be respected again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void holdOfOutgoingQueueAppliesAgainIfDisconnectFails() throws Exception {
        final IllegalStateException interceptorException = new IllegalStateException(
                        "Thrown by test presence interceptor");

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            connection.addPresenceInterceptor(presenceBuilder -> {
                throw interceptorException;
            }, presence -> true);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                module.holdOutgoingQueue = true;
                Presence unavailablePresence = StanzaBuilder.buildPresence("unavailable-presence")
                                .ofType(Presence.Type.unavailable)
                                .build();
                assertSame(interceptorException, assertThrows(IllegalStateException.class,
                                () -> connection.disconnect(unavailablePresence)));
                assertTrue(connection.isConnected());

                Message queuedMessage = StanzaBuilder.buildMessage("queued").build();
                connection.sendStanza(queuedMessage);
                // The transport asks whether there is something to send, as the message is in the outgoing queue. The
                // connection only asks the hooks whether the queue is on hold if it does not ignore the hold.
                // Otherwise it hands the message to the transport.
                waitFor(() -> module.outgoingQueueHoldAnswered || module.getHandedToTransport().contains(queuedMessage),
                                "the decision whether the queued message is withheld");
                assertFalse(module.getHandedToTransport().contains(queuedMessage),
                                "The queued message was handed to the transport");

                // The transport still sends a priority element, but not the queued message.
                module.priorityElements.add(StanzaBuilder.buildMessage("priority").build());
                module.notifyAboutNewOutgoingElements();
                received.waitFor("id='priority'");
                assertFalse(module.getHandedToTransport().contains(queuedMessage),
                                "The queued message was handed to the transport");
                assertFalse(received.contains("id='queued'"));
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A stanza which the connection accepted before its outgoing queue got shut down is sent ahead of the closing
     * stream element. This is guaranteed because the queue is not shut down, and the closing stream element is not
     * made available, while a thread retrieves an outgoing element. Note that this is what this test checks: the
     * interleavings which would otherwise send an element after the closing stream element, or lose the closing stream
     * element, can not be forced by a test.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzaAcceptedBeforeShutdownIsSentAheadOfClosingStreamElement() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // The thread which retrieves the first message for the transport is held within the retrieval.
                Message first = StanzaBuilder.buildMessage("first").build();
                module.elementWhichBlocksHandover = first;
                connection.sendStanza(first);
                assertTrue(module.handoverBlocked.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.setDaemon(true);
                streamCloser.start();

                FutureTask<Void> disconnect = new FutureTask<>(() -> {
                    connection.disconnect();
                    return null;
                });
                Thread disconnectThread = new Thread(disconnect, "ModularConnectionHooksTest Disconnect");
                disconnectThread.setDaemon(true);
                disconnectThread.start();

                // Wait until the disconnecting thread is about to shut down the outgoing queue, which it must not do
                // while an element is retrieved.
                waitFor(() -> module.beforeStreamCloseCount == 1, "the stream to be about to be closed");
                waitFor(() -> disconnectThread.getState() != Thread.State.RUNNABLE,
                                "the disconnecting thread to wait");

                // The outgoing queue is not shut down yet, hence this stanza is accepted.
                Message second = StanzaBuilder.buildMessage("second").build();
                connection.sendStanza(second);

                module.continueHandover.countDown();
                disconnect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                streamCloser.join(TIMEOUT_MILLIS);

                int firstIndex = received.indexOf("id='first'");
                int secondIndex = received.indexOf("id='second'");
                int streamCloseIndex = received.indexOf("</stream:stream>");
                assertTrue(firstIndex >= 0);
                assertTrue(firstIndex < secondIndex);
                assertTrue(secondIndex < streamCloseIndex);

                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertFalse(afterDisconnect.instant);
                assertTrue(afterDisconnect.unsentElements.isEmpty());
            } finally {
                module.continueHandover.countDown();
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    @Test
    public void shutdownHookGetsUnsentElementsOnInstantShutdown() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket firstSocket = server.get();
            Message firstMessage = StanzaBuilder.buildMessage("first").setBody("first").build();
            Message secondMessage = StanzaBuilder.buildMessage("second").setBody("second").build();
            try {
                module.holdOutgoingQueue = true;
                connection.sendStanza(firstMessage);
                connection.sendStanza(secondMessage);
            } finally {
                connection.instantShutdown();
                firstSocket.close();
            }

            assertEquals(0, module.beforeStreamCloseCount);
            assertEquals(1, module.afterDisconnects.size());
            AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
            assertTrue(afterDisconnect.instant);
            assertNull(afterDisconnect.cause);
            assertEquals(Arrays.asList(firstMessage, secondMessage), afterDisconnect.unsentElements);

            // A shutdown of a connection which is already disconnected does not invoke the hook again.
            connection.instantShutdown();
            assertEquals(1, module.afterDisconnects.size());

            // The unsent elements are no longer in the outgoing queue. So the first element the server receives on
            // the next connection is the stream open.
            module.holdOutgoingQueue = false;
            FutureTask<String> secondServer = XmppTcpTransportModuleTest.acceptAndReturnStartOfStream(serverSocket);
            try {
                connection.connect();
                assertEquals("<stream", secondServer.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
            } finally {
                connection.instantShutdown();
            }
            assertEquals(2, module.afterDisconnects.size());
            assertTrue(module.afterDisconnects.get(1).unsentElements.isEmpty());
        }
    }

    /**
     * The hook is notified if the user disconnects a connection which is not connected, as this is the request to
     * give up what a module retained of the previous connection. An instant shutdown is no such request.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void shutdownHookIsNotifiedIfDisconnectedConnectionIsDisconnected() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            connection.instantShutdown();
            socket.close();
            assertEquals(1, module.afterDisconnects.size());
            assertEquals(0, module.disconnectRequestedWhileDisconnectedCount);

            connection.instantShutdown();
            assertEquals(0, module.disconnectRequestedWhileDisconnectedCount);

            connection.disconnect();
            assertEquals(1, module.disconnectRequestedWhileDisconnectedCount);
            assertEquals(1, module.afterDisconnects.size());
            assertEquals(0, module.beforeStreamCloseCount);
        }
    }

    @Test
    public void shutdownHookGetsCauseOfConnectionError() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                // The server closes the TCP connection without closing the stream.
                socket.close();

                waitFor(() -> !module.afterDisconnects.isEmpty(), "the connection to be shut down");
                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertTrue(afterDisconnect.instant);
                assertInstanceOf(EOFException.class, afterDisconnect.cause);
                assertEquals(0, module.beforeStreamCloseCount);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A shutdown hook which throws when the stream is about to be closed must not abort the shutdown: the remaining
     * hooks are invoked, the stream is closed and the connection is disconnected.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsClosedIfBeforeStreamCloseHookThrows() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // Close the stream as soon as the client closes its stream.
                Thread streamCloser = new Thread(() -> {
                    try {
                        received.waitFor("</stream:stream>");
                        write(socket, "</stream:stream>");
                    } catch (IOException | InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
                streamCloser.setDaemon(true);
                streamCloser.start();

                module.throwInBeforeStreamClose = true;
                connection.disconnect();
                streamCloser.join(TIMEOUT_MILLIS);

                assertFalse(connection.isConnected());
                assertTrue(received.contains("</stream:stream>"));
                assertEquals(1, module.throwingBeforeStreamCloseCount);
                // The hook which is invoked after the throwing one was invoked as well.
                assertEquals(1, module.beforeStreamCloseCount);
                assertEquals(1, module.afterDisconnects.size());
                AfterDisconnect afterDisconnect = module.afterDisconnects.get(0);
                assertFalse(afterDisconnect.instant);
                assertNull(afterDisconnect.cause);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    @Test
    public void elementsAreOfferedToHookWhileDisconnected() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            Message message = StanzaBuilder.buildMessage("while-disconnected").setBody("Hi").build();

            // The connection was never connected.
            assertThrows(NotConnectedException.class, () -> connection.sendStanza(message));

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            connection.instantShutdown();
            socket.close();

            assertThrows(NotConnectedException.class, () -> connection.sendStanza(message));
            assertTrue(module.offeredWhileDisconnected.isEmpty());

            module.acceptElementsWhileDisconnected = true;
            connection.sendStanza(message);
            connection.sendStanzaNonBlocking(message);
            assertEquals(Arrays.asList(message, message), module.offeredWhileDisconnected);
        }
    }

    /**
     * A stanza which is sent while the stream of the connection is not established yet, that is, before a resource
     * is bound, is offered to the hooks. A hook which accepts elements while the connection is disconnected takes
     * care of the stanza, which would otherwise be sent via a stream that is not even authenticated. If no hook is
     * responsible, then the stanza is sent, as this is required for, e.g., in-band registration.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void stanzasAreOfferedToHookWhileStreamIsNotEstablished() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);

            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndOpenStream(serverSocket);
            // Note that the connection is connected, but not logged in.
            connection.connect();
            Socket socket = server.get();
            try {
                ReceivedFromClient received = new ReceivedFromClient(socket);

                // No hook is responsible for the stanza, hence it is sent.
                Message sent = StanzaBuilder.buildMessage("sent").setBody("Hi").build();
                connection.sendStanza(sent);
                received.waitFor("id='sent'");
                assertTrue(module.offeredWhileDisconnected.isEmpty());

                module.acceptElementsWhileDisconnected = true;
                Message offered = StanzaBuilder.buildMessage("offered").setBody("Hi").build();
                Message offeredNonBlocking = StanzaBuilder.buildMessage("offered-non-blocking").setBody("Hi").build();
                connection.sendStanza(offered);
                connection.sendStanzaNonBlocking(offeredNonBlocking);
                assertEquals(Arrays.asList(offered, offeredNonBlocking), module.offeredWhileDisconnected);

                // Elements which are not stanzas are not offered to the hooks. And the stanzas the hook accepted were
                // not sent.
                connection.sendNonza(Compressed.INSTANCE);
                received.waitFor("<compressed");
                assertFalse(received.contains("id='offered"));
                assertEquals(2, module.offeredWhileDisconnected.size());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * An element which was sent while the connection tried to connect, but which could not be sent because the attempt
     * failed, is offered to the hooks like an element which is sent while the connection is disconnected. Note that a
     * stanza would already have been offered to the hooks when it was sent, see
     * {@link #stanzasAreOfferedToHookWhileStreamIsNotEstablished()}, which is why this test sends a nonza.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void unsentElementsAreOfferedToHookIfConnectFails() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // The attempt to connect must not fail because of a timeout, as it would then depend on the timing whether
            // the element below is sent while the connection still tries to connect. Hence use a reply timeout which
            // is larger than the timeout of this test.
            connection.setReplyTimeout(120_000);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            module.acceptElementsWhileDisconnected = true;

            // A server which accepts the TCP connection, but never opens the stream.
            FutureTask<Socket> silentServer = new FutureTask<>(() -> serverSocket.accept());
            new Thread(silentServer, "ModularConnectionHooksTest Silent Server").start();

            FutureTask<Exception> connect = new FutureTask<>(() -> {
                try {
                    connection.connect();
                    return null;
                } catch (Exception e) {
                    return e;
                }
            });
            Thread connectThread = new Thread(connect, "ModularConnectionHooksTest Connect");
            connectThread.setDaemon(true);
            connectThread.start();

            // Wait until the stream open was handed to the transport, then hold the outgoing queue, so that the
            // nonza below is not sent.
            waitFor(() -> !module.getHandedToTransport().isEmpty(), "the stream open to be sent");
            module.holdOutgoingQueue = true;
            connection.sendNonza(Compressed.INSTANCE);
            assertTrue(module.offeredWhileDisconnected.isEmpty());

            // The server closes the TCP connection, which lets the attempt to connect fail.
            silentServer.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).close();
            assertInstanceOf(SmackException.class, connect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

            assertFalse(connection.isConnected());
            assertEquals(Collections.singletonList(Compressed.INSTANCE), module.offeredWhileDisconnected);
            // The hook is not notified about a disconnect, as the connection was never connected.
            assertTrue(module.afterDisconnects.isEmpty());
        }
    }

    /**
     * If a hook throws when it is offered an element which could not be sent because the attempt to connect failed,
     * then the attempt still fails with its original exception, and the remaining elements are still offered.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectFailureIsKeptIfHookThrowsForUnsentElement() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // See unsentElementsAreOfferedToHookIfConnectFails() for the reply timeout.
            connection.setReplyTimeout(120_000);
            HooksModule module = connection.getConnectionModuleFor(HooksModuleDescriptor.class);
            module.acceptElementsWhileDisconnected = true;

            // A server which accepts the TCP connection, but never opens the stream.
            FutureTask<Socket> silentServer = new FutureTask<>(() -> serverSocket.accept());
            new Thread(silentServer, "ModularConnectionHooksTest Silent Server").start();

            FutureTask<Exception> connect = new FutureTask<>(() -> {
                try {
                    connection.connect();
                    return null;
                } catch (Exception e) {
                    return e;
                }
            });
            Thread connectThread = new Thread(connect, "ModularConnectionHooksTest Connect");
            connectThread.setDaemon(true);
            connectThread.start();

            // Wait until the stream open was handed to the transport, then hold the outgoing queue, so that the
            // elements below are not sent.
            waitFor(() -> !module.getHandedToTransport().isEmpty(), "the stream open to be sent");
            module.holdOutgoingQueue = true;
            connection.sendNonza(Compressed.INSTANCE);
            connection.sendNonza(TlsProceed.INSTANCE);
            assertTrue(module.offeredWhileDisconnected.isEmpty());

            // The hook throws once the first of the two elements is offered.
            module.throwWhenOfferedWhileDisconnected = Compressed.INSTANCE;

            // The server closes the TCP connection, which lets the attempt to connect fail.
            silentServer.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).close();
            assertInstanceOf(SmackException.class, connect.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));

            assertFalse(connection.isConnected());
            assertEquals(Collections.singletonList(TlsProceed.INSTANCE), module.offeredWhileDisconnected);
        }
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket) throws IOException {
        ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppAddressAndPassword("alice@example.org", "secret")
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled);
        configurationBuilder.addModule(new HooksModuleDescriptor());
        return new ModularXmppClientToServerConnection(configurationBuilder.build());
    }

    private static void write(Socket socket, String string) throws IOException {
        OutputStream outputStream = socket.getOutputStream();
        outputStream.write(string.getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    private static void waitFor(Supplier<Boolean> condition, String waitFor) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (!condition.get()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Timeout while waiting for " + waitFor);
            }
            Thread.sleep(10);
        }
    }

    /**
     * Collects what the client sent to the server.
     */
    private static final class ReceivedFromClient {
        private final StringBuilder received = new StringBuilder();

        ReceivedFromClient(Socket socket) {
            Thread thread = new Thread(() -> {
                byte[] buffer = new byte[8 * 1024];
                try {
                    InputStream inputStream = socket.getInputStream();
                    int read;
                    while ((read = inputStream.read(buffer)) >= 0) {
                        // The test elements only consist of ASCII characters.
                        String string = new String(buffer, 0, read, StandardCharsets.UTF_8);
                        synchronized (received) {
                            received.append(string);
                        }
                    }
                } catch (IOException e) {
                    // The socket was closed at the end of the test.
                }
            }, "ModularConnectionHooksTest Received From Client");
            thread.setDaemon(true);
            thread.start();
        }

        boolean contains(String string) {
            return indexOf(string) >= 0;
        }

        int indexOf(String string) {
            synchronized (received) {
                return received.indexOf(string);
            }
        }

        void waitFor(String string) throws InterruptedException {
            ModularConnectionHooksTest.waitFor(() -> contains(string), "'" + string + "' to be received");
        }
    }

    private static final class AfterDisconnect {
        private final boolean instant;
        private final Exception cause;
        private final List<TopLevelStreamElement> unsentElements;

        private AfterDisconnect(boolean instant, Exception cause, List<TopLevelStreamElement> unsentElements) {
            this.instant = instant;
            this.cause = cause;
            this.unsentElements = new ArrayList<>(unsentElements);
        }
    }

    private static final class HooksModuleDescriptor extends ModularXmppClientToServerConnectionModuleDescriptor {

        @Override
        protected Set<Class<? extends StateDescriptor>> getStateDescriptors() {
            return Collections.emptySet();
        }

        @Override
        protected HooksModule constructXmppConnectionModule(
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            return new HooksModule(this, connectionInternal);
        }
    }

    /**
     * A connection module which registers all kinds of hooks and records their invocations.
     */
    private static final class HooksModule extends ModularXmppClientToServerConnectionModule<HooksModuleDescriptor> {

        private final List<String> incomingEvents = Collections.synchronizedList(new ArrayList<>());

        private final Queue<TopLevelStreamElement> priorityElements = new ConcurrentLinkedQueue<>();

        /**
         * If set, then this element becomes a priority element once the closing stream element was handed to the
         * transport. Like a real module, the hook discards it once the connection got disconnected, and records in
         * {@link #lateElementPendingAtDisconnect} whether it was still pending at this point.
         */
        private volatile TopLevelStreamElement priorityElementAfterStreamClose;
        private volatile boolean lateElementPendingAtDisconnect;

        private final List<TopLevelStreamElement> handedToTransport = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean holdOutgoingQueue;

        /**
         * Set once the hook answered that the outgoing queue is on hold because {@link #holdOutgoingQueue} is set. Note
         * that the connection does not ask the hooks while it ignores the hold.
         */
        private volatile boolean outgoingQueueHoldAnswered;

        /**
         * If set, then the hook stops holding the outgoing queue, and notifies the connection about it, when it is
         * asked the next time if the queue is on hold by the thread that just processed an incoming stanza. But it
         * still answers that the queue is on hold.
         */
        private volatile boolean releaseOutgoingQueueAfterNextIncomingStanza;
        private volatile Thread threadWhichProcessedIncomingStanza;

        /**
         * If set, then this is run by the thread which processes the next incoming stanza, when this thread asks the
         * next time whether there is a priority element. The transport asks this after it finished the channel
         * selected callback which read the stanza, and before it requests the interest ops of this callback. And it
         * asks once more after it requested them, upon which {@link #interestOpsRequestedAfterRun} is released.
         */
        private volatile Runnable runAfterCallbackOfNextIncomingStanza;
        private volatile Thread threadWhichRunsAfterCallback;
        private volatile boolean ranAfterCallback;
        private final CountDownLatch interestOpsRequestedAfterRun = new CountDownLatch(1);

        /**
         * If set, then this thread is blocked when it checks whether the write interest is required for the second
         * time, until {@link #continueAfterFinalWriteInterestCheck} is released. A channel selected callback which does
         * not request the write interest performs this check once before and once after it requested its interest
         * ops, and the second check is the last thing the callback does. A callback which requests the write interest
         * performs the check only once.
         */
        private volatile Thread threadWhichBlocksInFinalWriteInterestCheck;
        private int writeInterestChecks;
        private final CountDownLatch blockedInFinalWriteInterestCheck = new CountDownLatch(1);
        private final CountDownLatch continueAfterFinalWriteInterestCheck = new CountDownLatch(1);

        private volatile boolean acceptElementsWhileDisconnected;
        private final List<TopLevelStreamElement> offeredWhileDisconnected = Collections.synchronizedList(
                        new ArrayList<>());

        /**
         * If set, then the thread which hands this element to the transport is blocked, while the hook is notified
         * about the handover, until {@link #continueHandover} is released.
         */
        private volatile TopLevelStreamElement elementWhichBlocksHandover;
        private final CountDownLatch handoverBlocked = new CountDownLatch(1);
        private final CountDownLatch continueHandover = new CountDownLatch(1);

        /**
         * If set, then the hook throws when this element is offered while the connection is disconnected.
         */
        private volatile TopLevelStreamElement throwWhenOfferedWhileDisconnected;

        private volatile boolean throwInBeforeStreamClose;
        private volatile int throwingBeforeStreamCloseCount;
        private volatile int beforeStreamCloseCount;
        private volatile int beforeStreamCloseCountWhenStreamCloseWasHandedToTransport;
        private volatile int disconnectRequestedWhileDisconnectedCount;
        private final List<AfterDisconnect> afterDisconnects = Collections.synchronizedList(new ArrayList<>());

        private HooksModule(HooksModuleDescriptor moduleDescriptor,
                        ModularXmppClientToServerConnectionInternal connectionInternal) {
            super(moduleDescriptor, connectionInternal);

            connectionInternal.addIncomingStanzaHook(() -> {
                incomingEvents.add("stanza");
                if (releaseOutgoingQueueAfterNextIncomingStanza) {
                    threadWhichProcessedIncomingStanza = Thread.currentThread();
                }
                if (runAfterCallbackOfNextIncomingStanza != null) {
                    threadWhichRunsAfterCallback = Thread.currentThread();
                }
            });
            connectionInternal.addNonzaListener(Compressed.class, compressed -> incomingEvents.add("nonza"));

            connectionInternal.addOutgoingElementHook(new OutgoingElementHook() {
                @Override
                public boolean hasPriorityElement() {
                    if (Thread.currentThread().equals(threadWhichBlocksInFinalWriteInterestCheck)
                                    && isInvokedByWriteInterestCheck() && ++writeInterestChecks == 2) {
                        threadWhichBlocksInFinalWriteInterestCheck = null;
                        blockedInFinalWriteInterestCheck.countDown();
                        try {
                            continueAfterFinalWriteInterestCheck.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    if (Thread.currentThread().equals(threadWhichRunsAfterCallback)) {
                        final Runnable runnable = runAfterCallbackOfNextIncomingStanza;
                        if (runnable != null) {
                            // Note that the runnable may cause this method to be invoked again by this thread.
                            runAfterCallbackOfNextIncomingStanza = null;
                            runnable.run();
                            ranAfterCallback = true;
                        } else if (ranAfterCallback) {
                            threadWhichRunsAfterCallback = null;
                            interestOpsRequestedAfterRun.countDown();
                        }
                    }
                    return !priorityElements.isEmpty();
                }

                @Override
                public TopLevelStreamElement pollPriorityElement() {
                    return priorityElements.poll();
                }

                @Override
                public boolean isOutgoingQueueOnHold() {
                    if (Thread.currentThread().equals(threadWhichProcessedIncomingStanza)) {
                        threadWhichProcessedIncomingStanza = null;
                        releaseOutgoingQueueAfterNextIncomingStanza = false;
                        holdOutgoingQueue = false;
                        connectionInternal.notifyAboutNewOutgoingElements();
                        return true;
                    }
                    final boolean hold = holdOutgoingQueue;
                    if (hold) {
                        outgoingQueueHoldAnswered = true;
                    }
                    return hold;
                }

                @Override
                public void onElementHandedToTransport(TopLevelStreamElement element) {
                    if (element instanceof AbstractStreamClose) {
                        beforeStreamCloseCountWhenStreamCloseWasHandedToTransport = beforeStreamCloseCount;
                        final TopLevelStreamElement lateElement = priorityElementAfterStreamClose;
                        if (lateElement != null) {
                            priorityElements.add(lateElement);
                        }
                    }
                    handedToTransport.add(element);

                    if (element.equals(elementWhichBlocksHandover)) {
                        handoverBlocked.countDown();
                        try {
                            // The timeout ensures that the thread, which is shared by the connections, is not
                            // blocked forever if the test fails.
                            continueHandover.await(TIMEOUT_MILLIS / 2, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }

                @Override
                public boolean acceptsElementsWhileDisconnected() {
                    return acceptElementsWhileDisconnected;
                }

                @Override
                public boolean offerWhileDisconnected(TopLevelStreamElement element) {
                    if (element.equals(throwWhenOfferedWhileDisconnected)) {
                        throw new IllegalStateException("Test exception thrown by an outgoing element hook");
                    }
                    if (!acceptElementsWhileDisconnected) {
                        return false;
                    }
                    offeredWhileDisconnected.add(element);
                    return true;
                }
            });

            // This hook is registered first, so that it is invoked before the hook which records the invocations.
            connectionInternal.addConnectionShutdownHook(new ConnectionShutdownHook() {
                @Override
                @SuppressWarnings("NonAtomicVolatileUpdate")
                public void beforeStreamClose() {
                    if (!throwInBeforeStreamClose) {
                        return;
                    }
                    throwingBeforeStreamCloseCount++;
                    throw new IllegalStateException("Test exception thrown by a connection shutdown hook");
                }
            });

            connectionInternal.addConnectionShutdownHook(new ConnectionShutdownHook() {
                @Override
                @SuppressWarnings("NonAtomicVolatileUpdate")
                public void beforeStreamClose() {
                    beforeStreamCloseCount++;
                }

                @Override
                public void afterDisconnect(boolean instant, Exception cause,
                                List<TopLevelStreamElement> unsentElements) {
                    final TopLevelStreamElement lateElement = priorityElementAfterStreamClose;
                    if (lateElement != null) {
                        lateElementPendingAtDisconnect = priorityElements.remove(lateElement);
                    }
                    afterDisconnects.add(new AfterDisconnect(instant, cause, unsentElements));
                }

                @Override
                @SuppressWarnings("NonAtomicVolatileUpdate")
                public void disconnectRequestedWhileDisconnected() {
                    disconnectRequestedWhileDisconnectedCount++;
                }
            });
        }

        private void notifyAboutNewOutgoingElements() {
            connectionInternal.notifyAboutNewOutgoingElements();
        }

        private List<TopLevelStreamElement> getHandedToTransport() {
            synchronized (handedToTransport) {
                return new ArrayList<>(handedToTransport);
            }
        }

        /**
         * Wait until the reactor applied the interest ops which were requested so far. The reactor applies those
         * requests one after another, in the order in which they were made. Hence this requests the interest ops of a
         * channel of its own, which never becomes ready, and waits until they are applied.
         */
        private void awaitRequestedInterestOpsApplied() throws IOException, InterruptedException {
            Pipe pipe = Pipe.open();
            try {
                pipe.source().configureBlocking(false);
                SelectionKey markerKey = connectionInternal.registerWithSelector(pipe.source(), 0,
                                (channel, key) -> { });
                connectionInternal.setInterestOps(markerKey, SelectionKey.OP_READ);
                waitFor(() -> markerKey.interestOps() == SelectionKey.OP_READ,
                                "the reactor to apply the requested interest ops");
            } finally {
                pipe.source().close();
                pipe.sink().close();
            }
        }

        private static boolean isInvokedByWriteInterestCheck() {
            for (StackTraceElement stackTraceElement : new Throwable().getStackTrace()) {
                if (stackTraceElement.getClassName().equals(XmppTcpTransportModule.class.getName())
                                && stackTraceElement.getMethodName().equals("isWriteInterestRequired")) {
                    return true;
                }
            }
            return false;
        }
    }
}
