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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.ArrayBlockingQueueWithShutdown;

import org.junit.jupiter.api.Test;

public class XmppTcpTransportModuleTest extends SmackTestSuite {

    private static final String SERVER_STREAM_OPEN_AND_FEATURES = "<stream:stream xmlns='jabber:client'"
                    + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>"
                    + "<stream:features>"
                    + "<mechanisms xmlns='urn:ietf:params:xml:ns:xmpp-sasl'><mechanism>PLAIN</mechanism></mechanisms>"
                    + "</stream:features>";

    @Test
    public void streamOpenIsWrittenWithOneWriteCall() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                                XmppTcpTransportModuleDescriptor.class);
                // The stream open is the only top-level element sent so far.
                assertEquals(1, tcpTransportModule.getStats().networkWriteCalls);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    @Test
    public void sendingListenerIsInvokedForElementWrittenInMultipleCallbacks() throws Exception {
        // A message exceeding the maximum number of bytes written per channel selected callback is written in multiple
        // callbacks.
        char[] body = new char[XmppTcpTransportModule.CALLBACK_MAX_BYTES_WRITEN + 1024 * 1024];
        Arrays.fill(body, 'a');
        Message message = StanzaBuilder.buildMessage("large-message")
                        .setBody(new String(body))
                        .build();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                startDraining(socket);

                CompletableFuture<Stanza> sentStanza = new CompletableFuture<>();
                connection.addStanzaSendingListener(sentStanza::complete, StanzaTypeFilter.MESSAGE);
                connection.sendStanza(message);

                assertEquals(message.getStanzaId(), sentStanza.get(30, TimeUnit.SECONDS).getStanzaId());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * An element which is sent in response to a received element must be written right away. The responding thread
     * sends the element while the reactor thread, which just processed the received element, finishes the channel
     * selected callback. The request for the write interest of the responding thread must not get lost at this
     * point, as otherwise the element would not be written until the channel is selected for another reason.
     * <p>
     * This is, for example, what happens after a successful SASL authentication, where the thread which performs the
     * login sends the stream open as soon as the 'success' element was processed.
     * </p>
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void elementSentInResponseToReceivedElementIsWrittenRightAway() throws Exception {
        // The number of rounds is a trade-off between the duration of the test and the probability to hit the short
        // period in which the write interest got lost.
        final int rounds = 5000;
        final int responseTimeoutMillis = 10 * 1000;
        final byte[] endOfMessage = "</message>".getBytes(StandardCharsets.UTF_8);

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            connection.connect();
            Socket socket = server.get();
            StanzaCollector collector = connection.createStanzaCollector(StanzaTypeFilter.MESSAGE);
            try {
                // The server sends a message and waits for the response of the client, before it sends the next one.
                // Hence nothing but the pending response causes the channel of the client to be selected.
                FutureTask<Void> pingingServer = new FutureTask<>(() -> {
                    socket.setSoTimeout(responseTimeoutMillis);
                    InputStream inputStream = socket.getInputStream();
                    OutputStream outputStream = socket.getOutputStream();
                    for (int round = 0; round < rounds; round++) {
                        String ping = "<message from='example.org' id='ping-" + round + "'><body>ping</body></message>";
                        outputStream.write(ping.getBytes(StandardCharsets.UTF_8));
                        outputStream.flush();

                        // Read until the end of the response.
                        int matched = 0;
                        while (matched < endOfMessage.length) {
                            int b = inputStream.read();
                            if (b < 0) {
                                throw new IOException("Unexpected end of stream in round " + round);
                            }
                            if (b == endOfMessage[matched]) {
                                matched++;
                            } else {
                                matched = b == endOfMessage[0] ? 1 : 0;
                            }
                        }
                    }
                    return null;
                });
                new Thread(pingingServer, "XmppTcpTransportModuleTest Pinging Server").start();

                FutureTask<Void> respondingClient = new FutureTask<>(() -> {
                    for (int round = 0; round < rounds; round++) {
                        Message ping = collector.nextResult(2 * responseTimeoutMillis);
                        assertNotNull(ping, "No message received in round " + round);
                        connection.sendStanza(StanzaBuilder.buildMessage("pong-" + round).setBody("pong").build());
                    }
                    return null;
                });
                new Thread(respondingClient, "XmppTcpTransportModuleTest Responding Client").start();

                // This fails with a SocketTimeoutException if a response of the client was not written.
                pingingServer.get();
                respondingClient.get();
            } finally {
                collector.cancel();
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A channel selected callback which has nothing to write must not revoke the write interest which was requested by
     * a callback that another thread performed in the meantime, that is, after the first callback released its lock
     * and before it requested its interest ops. If the callback in between could only write a part of an element, then
     * the rest of the element would not be written until the channel is selected for another reason.
     * <p>
     * In order to perform a callback at this very moment, this test holds the lock of the outgoing queue of the
     * connection, which the first callback requires when it checks, right before it requests its interest ops, if
     * there are outgoing elements.
     * </p>
     * <p>
     * Note that this test can not fail if the transport behaves correctly. But it is conceivable that it passes even
     * though the write interest got revoked, if the revoked write interest is still in effect when the server starts
     * to read.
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

            // Note that this server does not read after it opened the stream.
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);
            connection.connect();
            Socket socket = server.get();

            Field outgoingElementsQueueField = ModularXmppClientToServerConnection.class.getDeclaredField(
                            "outgoingElementsQueue");
            outgoingElementsQueueField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ArrayBlockingQueueWithShutdown<TopLevelStreamElement> outgoingElementsQueue = (ArrayBlockingQueueWithShutdown<TopLevelStreamElement>) outgoingElementsQueueField.get(
                            connection);
            Field queueLockField = ArrayBlockingQueueWithShutdown.class.getDeclaredField("lock");
            queueLockField.setAccessible(true);
            ReentrantLock queueLock = (ReentrantLock) queueLockField.get(outgoingElementsQueue);

            CompletableFuture<Stanza> sentStanza = new CompletableFuture<>();
            connection.addStanzaSendingListener(sentStanza::complete, StanzaTypeFilter.MESSAGE);

            // Stanza filters are invoked by the thread which performs the channel selected callback, while it reads.
            // This filter holds the thread until the lock of the outgoing queue is held by this test.
            CompletableFuture<Thread> callbackThread = new CompletableFuture<>();
            CountDownLatch queueLocked = new CountDownLatch(1);
            StanzaCollector collector = connection.createStanzaCollector(stanza -> {
                if (callbackThread.complete(Thread.currentThread())) {
                    try {
                        queueLocked.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return false;
            });
            try {
                OutputStream outputStream = socket.getOutputStream();
                String message = "<message from='example.org'><body>Hi</body></message>";
                outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                final Thread firstCallbackThread = callbackThread.get(30, TimeUnit.SECONDS);

                queueLock.lock();
                try {
                    queueLocked.countDown();
                    // Wait until the first callback released its lock and is about to check if there are outgoing
                    // elements, for which it requires the lock of the outgoing queue.
                    final long deadline = System.currentTimeMillis() + 30_000;
                    while (!queueLock.hasQueuedThread(firstCallbackThread)) {
                        if (System.currentTimeMillis() > deadline) {
                            throw new AssertionError("The callback did not check for outgoing elements");
                        }
                        Thread.sleep(10);
                    }

                    // Perform another callback, like another thread could do at this very moment. It starts to write
                    // the large message, but it can only write a part of it, hence it requests the write interest.
                    outgoingElementsQueue.put(largeMessage);
                    tcpTransportModule.callChannelSelectedCallback(false, false);
                    assertFalse(sentStanza.isDone());
                } finally {
                    // The first callback now finds the outgoing queue empty, and requests its interest ops, which do
                    // not include the write interest.
                    queueLock.unlock();
                }

                // Give the first callback the time to request its interest ops. This is not required for this test to
                // pass, it only ensures that this test fails if the write interest gets revoked.
                Thread.sleep(250);

                // The rest of the message is written once the server reads.
                startDraining(socket);
                assertEquals(largeMessage.getStanzaId(), sentStanza.get(30, TimeUnit.SECONDS).getStanzaId());
            } finally {
                queueLocked.countDown();
                collector.cancel();
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * The thread which establishes TLS, and which holds the monitor of the connection while doing so, must not wait
     * for the lock of the channel selected callback. A reactor thread which reports a connection error holds this lock
     * while it waits for the monitor of the connection, in order to shut the connection down. This was, for example,
     * a deadlock if the server sent a stream error right after the 'proceed' element: the reactor thread which
     * processed 'proceed' also processed the stream error, while the connecting thread was about to initiate the TLS
     * handshake.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamErrorAfterTlsProceedDoesNotDeadlock() throws Exception {
        final String tlsNamespace = "urn:ietf:params:xml:ns:xmpp-tls";
        final String streamOpenAndFeatures = "<stream:stream xmlns='jabber:client'"
                        + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>"
                        + "<stream:features><starttls xmlns='" + tlsNamespace + "'><required/></starttls></stream:features>";
        // Both elements are sent at once, so that the client processes them within the same channel selected callback.
        final String proceedAndStreamError = "<proceed xmlns='" + tlsNamespace + "'/>"
                        + "<stream:error><internal-server-error xmlns='urn:ietf:params:xml:ns:xmpp-streams'/></stream:error>";

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<Void> connectReturned = new CompletableFuture<>();
            FutureTask<Void> server = new FutureTask<>(() -> {
                try (Socket socket = serverSocket.accept()) {
                    InputStream inputStream = socket.getInputStream();
                    OutputStream outputStream = socket.getOutputStream();
                    // Consume the stream open of the client, then the 'starttls' element. Both consist of a single tag.
                    for (int tag = 0; tag < 2; tag++) {
                        int b;
                        do {
                            b = inputStream.read();
                            if (b < 0) {
                                throw new IOException("Unexpected end of stream");
                            }
                        } while (b != '>');

                        String response = tag == 0 ? streamOpenAndFeatures : proceedAndStreamError;
                        outputStream.write(response.getBytes(StandardCharsets.UTF_8));
                        outputStream.flush();
                    }

                    // Keep the connection open until the client is done.
                    connectReturned.get(60, TimeUnit.SECONDS);
                }
                return null;
            });
            new Thread(server, "XmppTcpTransportModuleTest Server").start();

            ModularXmppClientToServerConnectionConfiguration configuration = ModularXmppClientToServerConnectionConfiguration.builder()
                            .setXmppAddressAndPassword("alice@example.org", "secret")
                            .setHostAddress(serverSocket.getInetAddress())
                            .setPort(serverSocket.getLocalPort())
                            .setSecurityMode(SecurityMode.required)
                            .build();
            ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(configuration);
            FutureTask<Exception> connect = new FutureTask<>(() -> {
                try {
                    connection.connect();
                    return null;
                } catch (Exception e) {
                    return e;
                }
            });
            Thread connectThread = new Thread(connect, "XmppTcpTransportModuleTest Connect");
            // The thread would never terminate in case of a deadlock.
            connectThread.setDaemon(true);
            connectThread.start();
            try {
                // The attempt to connect fails, but it returns.
                Exception exception = connect.get(30, TimeUnit.SECONDS);
                assertInstanceOf(SmackException.class, exception);
            } finally {
                connectReturned.complete(null);
                // Note that the connection can not be shut down in case of a deadlock, as this requires its monitor.
                if (connect.isDone()) {
                    connection.instantShutdown();
                }
            }
        }
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket) throws IOException {
        ModularXmppClientToServerConnectionConfiguration configuration = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppAddressAndPassword("alice@example.org", "secret")
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .build();
        return new ModularXmppClientToServerConnection(configuration);
    }

    private static FutureTask<Socket> acceptAndOpenStream(ServerSocket serverSocket) {
        FutureTask<Socket> server = new FutureTask<>(() -> {
            Socket socket = serverSocket.accept();

            // Consume the client's stream open.
            InputStream inputStream = socket.getInputStream();
            int b;
            do {
                b = inputStream.read();
                if (b < 0) {
                    throw new IOException("Unexpected end of stream");
                }
            } while (b != '>');

            OutputStream outputStream = socket.getOutputStream();
            outputStream.write(SERVER_STREAM_OPEN_AND_FEATURES.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
            return socket;
        });
        new Thread(server, "XmppTcpTransportModuleTest Server").start();
        return server;
    }

    private static void startDraining(Socket socket) {
        Thread drainThread = new Thread(() -> {
            byte[] buffer = new byte[64 * 1024];
            try {
                InputStream inputStream = socket.getInputStream();
                while (inputStream.read(buffer) >= 0) {
                    // Discard the data.
                }
            } catch (IOException e) {
                // The socket was closed at the end of the test.
            }
        }, "XmppTcpTransportModuleTest Drain");
        drainThread.setDaemon(true);
        drainThread.start();
    }
}
