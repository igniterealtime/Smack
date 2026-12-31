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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.XMPPException.XMPPErrorException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.Presence;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.ThreadTestUtil;
import org.jivesoftware.smack.util.TLSUtils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.jxmpp.xml.splitter.InvalidXmlException;

public class XmppTcpTransportModuleTest extends SmackTestSuite {

    static final String SERVER_STREAM_OPEN_AND_FEATURES = "<stream:stream xmlns='jabber:client'"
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
     * If the connection is instantly shut down while an element is only partially written and while an incoming
     * element is only partially received, then the remains of those elements must not affect the stream of the next
     * connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void staleStreamStateIsDiscardedOnReconnect() throws Exception {
        // A message which is too large to be written at once, since the server does not read from the socket.
        char[] body = new char[XmppTcpTransportModule.CALLBACK_MAX_BYTES_WRITEN + 1024 * 1024];
        Arrays.fill(body, 'a');
        Message message = StanzaBuilder.buildMessage("large-message")
                        .setBody(new String(body))
                        .build();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // Use a small receive buffer, which is inherited by the accepted sockets, so that the client's write
            // stalls reliably.
            serverSocket.setReceiveBufferSize(8 * 1024);

            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);

            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket firstSocket = server.get();
            try {
                // Send the start of an element to the client, which never gets completed.
                OutputStream outputStream = firstSocket.getOutputStream();
                outputStream.write("<message from='example.org'><body>partial".getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                // Wait until the partial element was received.
                final long deadline = System.currentTimeMillis() + 30_000;
                while (tcpTransportModule.getStats().totalBytesRead <= SERVER_STREAM_OPEN_AND_FEATURES.length()) {
                    if (System.currentTimeMillis() > deadline) {
                        throw new AssertionError("The partial element was not received");
                    }
                    Thread.sleep(10);
                }

                long bytesWrittenBeforeMessage = tcpTransportModule.getStats().totalBytesWritten;
                connection.sendStanza(message);
                long bytesWritten = waitUntilWriteStalled(tcpTransportModule, bytesWrittenBeforeMessage);
                assertTrue(bytesWritten - bytesWrittenBeforeMessage < body.length,
                                "The message was written completely, hence this test can not test what it should");
            } finally {
                connection.instantShutdown();
                firstSocket.close();
            }

            FutureTask<String> secondServer = acceptAndReturnStartOfStream(serverSocket);
            try {
                connection.connect();
                assertEquals("<stream", secondServer.get(30, TimeUnit.SECONDS));
                assertTrue(connection.isConnected());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A runtime exception which is thrown within the channel selected callback, but not while an incoming element is
     * processed, must be reported as connection error too. Otherwise the connection would no longer read or write,
     * without anyone noticing. An example is an outgoing element which throws when it is serialized.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void runtimeExceptionInChannelSelectedCallbackIsReportedAsConnectionError() throws Exception {
        final IllegalStateException toXmlException = new IllegalStateException("Thrown by test nonza");
        final Nonza throwingNonza = new Nonza() {
            @Override
            public String getElementName() {
                return "throwing";
            }

            @Override
            public String getNamespace() {
                return "https://igniterealtime.org/projects/smack/test";
            }

            @Override
            public CharSequence toXML(XmlEnvironment xmlEnvironment) {
                throw toXmlException;
            }
        };

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            connection.connect();
            Socket socket = server.get();
            try {
                // The nonza is serialized by the thread which writes to the connection.
                connection.sendNonza(throwingNonza);

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertSame(toXmlException, exception);
                assertFalse(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A runtime exception which is thrown while an incoming element is processed, for example by a stanza filter, must
     * be reported as connection error. And it especially must not terminate the reactor thread.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void runtimeExceptionWhileProcessingElementIsReportedAsConnectionError() throws Exception {
        final IllegalStateException filterException = new IllegalStateException("Thrown by test stanza filter");

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            // Stanza filters are invoked by the thread which reads from the connection.
            connection.addAsyncStanzaListener(stanza -> { }, stanza -> {
                throw filterException;
            });
            connection.connect();
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                String message = "<message from='example.org'><body>Hi</body></message>";
                outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertSame(filterException, exception);
                assertFalse(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * An error, in contrast to an exception, which is thrown within the channel selected callback, but not while an
     * incoming element is processed, must be reported as connection error too, and must not terminate the reactor
     * thread. An example is an outgoing element which throws an error when it is serialized.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorInChannelSelectedCallbackIsReportedAsConnectionError() throws Exception {
        final AssertionError toXmlError = new AssertionError("Deliberately thrown by test nonza");
        final Nonza throwingNonza = new Nonza() {
            @Override
            public String getElementName() {
                return "throwing";
            }

            @Override
            public String getNamespace() {
                return "https://igniterealtime.org/projects/smack/test";
            }

            @Override
            public CharSequence toXML(XmlEnvironment xmlEnvironment) {
                throw toXmlError;
            }
        };

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            connection.connect();
            Socket socket = server.get();
            try {
                // The nonza is serialized by the thread which writes to the connection.
                connection.sendNonza(throwingNonza);

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertInstanceOf(IllegalStateException.class, exception);
                assertSame(toXmlError, exception.getCause());
                assertFalse(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
            }

            assertFurtherConnectionCanLogin(serverSocket);
        }
    }

    /**
     * An error, in contrast to an exception, which is thrown while an incoming element is processed, for example an
     * AssertionError thrown by a stanza filter, must be reported as connection error too. And it especially must not
     * terminate the reactor thread, which also serves the other connections.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorWhileProcessingElementIsReportedAsConnectionError() throws Exception {
        final AssertionError filterError = new AssertionError("Deliberately thrown by test stanza filter");

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                        LogRecordCounter transportLogRecords = LogRecordCounter.attachTo(XmppTcpTransportModule.class, Level.SEVERE)) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            // Stanza filters are invoked by the thread which reads from the connection.
            connection.addAsyncStanzaListener(stanza -> { }, stanza -> {
                throw filterError;
            });
            connection.connect();
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                String message = "<message from='example.org'><body>Hi</body></message>";
                outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertInstanceOf(IllegalStateException.class, exception);
                assertSame(filterError, exception.getCause());
                assertFalse(connection.isConnected());

                // The connection has to report the error itself, as it is not necessarily the TCP transport which
                // invokes it. Hence the error must not get as far as the channel selected callback of the transport,
                // which would log and report it as well.
                for (LogRecord logRecord : transportLogRecords.getRecords()) {
                    assertNotSame(filterError, logRecord.getThrown());
                }
            } finally {
                connection.instantShutdown();
                socket.close();
            }

            assertFurtherConnectionCanLogin(serverSocket);
        }
    }

    /**
     * Processing instructions are not allowed in XMPP, see RFC 6120 § 11.1.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void processingInstructionIsReportedAsConnectionError() throws Exception {
        invalidMessageIsReportedAsConnectionError(
                        "<message from='mallory@example.org'><body>Hi</body><?foo bar?></message>");
    }

    /**
     * An XML declaration within an element must not cause that the content which follows the declaration is treated as
     * top-level element, as this would allow to forge stanzas.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void xmlDeclarationWithinElementIsReportedAsConnectionError() throws Exception {
        invalidMessageIsReportedAsConnectionError("<message from='mallory@example.org'><foo xmlns='bar'>"
                        + "<?xml version='1.0'?><message from='bob@example.org'><body>Forged</body></message>");
    }

    private static void invalidMessageIsReportedAsConnectionError(String invalidMessage) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            List<String> receivedMessages = new CopyOnWriteArrayList<>();
            // Stanza filters are invoked by the thread which reads from the connection.
            connection.addAsyncStanzaListener(stanza -> { }, stanza -> {
                receivedMessages.add(stanza.getStanzaId());
                return false;
            });
            connection.connect();
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                String messages = "<message from='bob@example.org' id='valid'><body>Hi</body></message>"
                                + invalidMessage
                                + "<message from='bob@example.org' id='late'><body>Hi</body></message>";
                outputStream.write(messages.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertInstanceOf(InvalidXmlException.class, exception);
                assertFalse(connection.isConnected());
                assertEquals(Collections.singletonList("valid"), receivedMessages);
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * Assert that the reactor still serves connections, by connecting a further connection to the given server socket
     * and logging it in.
     *
     * @param serverSocket the server socket.
     * @throws Exception if an exception occurs.
     */
    private static void assertFurtherConnectionCanLogin(ServerSocket serverSocket) throws Exception {
        FutureTask<Socket> server = acceptAndLogin(serverSocket);
        ModularXmppClientToServerConnection connection = createConnectionWithAnonymousLogin(serverSocket);
        // The machine may be loaded, do not let connect() and login() fail because the scripted server was slow.
        connection.setReplyTimeout(30_000);
        try {
            connection.connect();
            connection.login();
            assertTrue(connection.isAuthenticated());
            server.get(30, TimeUnit.SECONDS).close();
        } finally {
            connection.instantShutdown();
        }
    }

    /**
     * A thread which reports a connection error from within the channel selected callback holds the lock of the
     * callback while it waits for the monitor of the connection, in order to shut the connection down. If the thread
     * which holds this monitor shuts the connection down itself and connects again, then this must not cause a
     * deadlock, even though connecting requires the state which is guarded by the lock of the callback.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void reconnectDoesNotDeadlockWithCallbackReportingConnectionError() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // Stanza filters are invoked by the thread which reads from the connection, within the channel selected
            // callback. This thread also reports the exception thrown by the filter as connection error.
            CompletableFuture<Thread> reportingThread = new CompletableFuture<>();
            connection.addAsyncStanzaListener(stanza -> { }, stanza -> {
                reportingThread.complete(Thread.currentThread());
                throw new IllegalStateException("Thrown by test stanza filter");
            });
            connection.connect();
            Socket socket = server.get();

            FutureTask<String> reconnect = new FutureTask<>(() -> {
                // Holding the monitor of the connection keeps the reporting thread from shutting the connection down.
                synchronized (connection) {
                    OutputStream outputStream = socket.getOutputStream();
                    String message = "<message from='example.org'><body>Hi</body></message>";
                    outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    awaitBlocked(reportingThread.get(30, TimeUnit.SECONDS), "instantShutdown");

                    connection.instantShutdown();
                    FutureTask<String> secondServer = acceptAndReturnStartOfStream(serverSocket);
                    // Note that connect() releases the monitor of the connection while it waits for the thread which
                    // reports the connection error.
                    connection.connect();
                    return secondServer.get(30, TimeUnit.SECONDS);
                }
            });
            // This is a daemon thread, as it would never terminate in case of a deadlock.
            Thread reconnectThread = new Thread(reconnect, "XmppTcpTransportModuleTest Reconnect");
            reconnectThread.setDaemon(true);
            reconnectThread.start();
            try {
                assertEquals("<stream", reconnect.get(60, TimeUnit.SECONDS));
                assertTrue(connection.isConnected());
            } finally {
                // Shutting the connection down requires its monitor, which is held by the reconnecting thread if this
                // test failed because of a deadlock. Note that such a deadlock also involves a reactor thread, which
                // is shared by all connections, hence tests which are run afterwards may fail too.
                if (reconnect.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * Wait until the given thread waits for a monitor.
     *
     * @param thread the thread.
     * @param methodName the name of the method the thread has to be within, or <code>null</code> for any.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static void awaitBlocked(Thread thread, String methodName) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 30_000;
        while (true) {
            if (thread.getState() == Thread.State.BLOCKED) {
                if (methodName == null) {
                    return;
                }
                for (StackTraceElement stackTraceElement : thread.getStackTrace()) {
                    if (stackTraceElement.getMethodName().equals(methodName)) {
                        return;
                    }
                }
            }
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Thread " + thread + " does not wait for a monitor");
            }
            Thread.sleep(10);
        }
    }

    /**
     * Elements which are still in the outgoing queue when the connection is shut down instantly must not be sent
     * ahead of the stream open of the next connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void queuedElementsAreNotSentOnReconnect() throws Exception {
        // A message which is too large to be written at once, since the server does not read from the socket. The
        // message which is sent after it stays in the outgoing queue.
        char[] body = new char[XmppTcpTransportModule.CALLBACK_MAX_BYTES_WRITEN + 1024 * 1024];
        Arrays.fill(body, 'a');
        Message largeMessage = StanzaBuilder.buildMessage("large-message")
                        .setBody(new String(body))
                        .build();
        Message queuedMessage = StanzaBuilder.buildMessage("queued-message").build();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            // Use a small receive buffer, which is inherited by the accepted sockets, so that the client's write
            // stalls reliably.
            serverSocket.setReceiveBufferSize(8 * 1024);

            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);

            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket firstSocket = server.get();
            try {
                long bytesWrittenBeforeMessage = tcpTransportModule.getStats().totalBytesWritten;
                connection.sendStanza(largeMessage);
                connection.sendStanza(queuedMessage);
                long bytesWritten = waitUntilWriteStalled(tcpTransportModule, bytesWrittenBeforeMessage);
                assertTrue(bytesWritten - bytesWrittenBeforeMessage < body.length,
                                "The message was written completely, hence this test can not test what it should");
            } finally {
                connection.instantShutdown();
                firstSocket.close();
            }

            FutureTask<String> secondServer = acceptAndReturnStartOfStream(serverSocket);
            try {
                connection.connect();
                assertEquals("<stream", secondServer.get(30, TimeUnit.SECONDS));
                assertTrue(connection.isConnected());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A thread which waits for free space in the full outgoing queue, while it holds the monitor of the connection,
     * must not keep an instant shutdown from shutting the connection down. An example is disconnect(), which sends the
     * unavailable presence while it holds the monitor.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void instantShutdownReleasesThreadWaitingForSpaceInOutgoingQueue() throws Exception {
        // A message which is too large to be written at once, since the server does not read from the socket.
        char[] body = new char[XmppTcpTransportModule.CALLBACK_MAX_BYTES_WRITEN + 1024 * 1024];
        Arrays.fill(body, 'a');
        Message largeMessage = StanzaBuilder.buildMessage("large-message")
                        .setBody(new String(body))
                        .build();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            serverSocket.setReceiveBufferSize(8 * 1024);

            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);

            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            connection.connect();
            Socket socket = server.get();
            FutureTask<Void> disconnect = null;
            try {
                long bytesWrittenBeforeMessage = tcpTransportModule.getStats().totalBytesWritten;
                connection.sendStanza(largeMessage);
                waitUntilWriteStalled(tcpTransportModule, bytesWrittenBeforeMessage);

                // Fill the outgoing queue.
                for (int i = 0;; i++) {
                    try {
                        connection.sendStanzaNonBlocking(StanzaBuilder.buildMessage("queued-" + i).build());
                    } catch (SmackException.OutgoingQueueFullException e) {
                        break;
                    }
                }

                // This thread holds the monitor of the connection while it waits for space in the outgoing queue.
                Presence unavailablePresence = StanzaBuilder.buildPresence()
                                .ofType(Presence.Type.unavailable)
                                .build();
                disconnect = new FutureTask<>(() -> {
                    connection.disconnect(unavailablePresence);
                    return null;
                });
                Thread disconnectThread = new Thread(disconnect, "XmppTcpTransportModuleTest Disconnect");
                // This is a daemon thread, as it would never terminate if the test fails.
                disconnectThread.setDaemon(true);
                disconnectThread.start();
                final long deadline = System.currentTimeMillis() + 30_000;
                while (disconnectThread.getState() != Thread.State.WAITING) {
                    if (System.currentTimeMillis() > deadline) {
                        throw new AssertionError("The disconnecting thread does not wait for space in the queue");
                    }
                    Thread.sleep(10);
                }

                FutureTask<Void> instantShutdown = new FutureTask<>(() -> {
                    connection.instantShutdown();
                    return null;
                });
                Thread instantShutdownThread = new Thread(instantShutdown,
                                "XmppTcpTransportModuleTest Instant Shutdown");
                instantShutdownThread.setDaemon(true);
                instantShutdownThread.start();

                instantShutdown.get(30, TimeUnit.SECONDS);
                assertFalse(connection.isConnected());
                // The unavailable presence could not be sent.
                final FutureTask<Void> finalDisconnect = disconnect;
                ExecutionException exception = assertThrows(ExecutionException.class,
                                () -> finalDisconnect.get(30, TimeUnit.SECONDS));
                assertInstanceOf(SmackException.NotConnectedException.class, exception.getCause());
            } finally {
                // Shutting the connection down requires its monitor, which is held by the disconnecting thread if
                // this test failed.
                if (disconnect == null || disconnect.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * If the server closes the TCP connection without closing the XMPP stream first, then the connection must notice
     * this and report it as connection error.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void closedTcpConnectionIsReportedAsConnectionError() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            CompletableFuture<Boolean> connectionClosed = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosed.complete(true);
                }
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            connection.connect();
            Socket socket = server.get();
            try {
                socket.close();

                Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                assertNotNull(exception);
                assertFalse(connection.isConnected());
                assertFalse(connectionClosed.isDone());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * The disconnect which follows a closing stream element of the server is performed asynchronously. If the
     * connection got disconnected and connected again before it is performed, then it must not disconnect the new
     * connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void staleStreamCloseDoesNotDisconnectNewConnection() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            AtomicInteger connectionClosedCount = new AtomicInteger();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosedCount.incrementAndGet();
                }
            });
            connection.connect();
            Socket socket = server.get();
            Socket secondSocket = null;
            try {
                final Thread disconnectingThread;
                // Holding the monitor of the connection keeps the thread which is going to perform the asynchronous
                // disconnect from proceeding, until the connection got disconnected and connected again.
                synchronized (connection) {
                    OutputStream outputStream = socket.getOutputStream();
                    outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();

                    // Wait until the thread which performs the asynchronous disconnect waits for the monitor.
                    disconnectingThread = awaitThreadBlockedBy(Thread.currentThread());

                    connection.disconnect();
                    assertFalse(connection.isConnected());

                    // connect() releases the monitor of the connection as long as a channel selected callback of the
                    // first connection is still being performed, which would let the thread proceed while the
                    // connection is disconnected. Hence wait until the callback finished. A callback of the first
                    // connection which is invoked later on notices that its selection key is no longer valid before it
                    // acquires the lock of the callback. Waiting while holding the monitor does not deadlock here: the
                    // connection is disconnected, hence the callback does not shut it down, and there is no stanza
                    // listener which could require the monitor.
                    XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                                    XmppTcpTransportModuleDescriptor.class);
                    final long callbackDeadline = System.currentTimeMillis() + 30_000;
                    while (tcpTransportModule.getTransport().isStillProcessingPreviousConnection()) {
                        if (System.currentTimeMillis() > callbackDeadline) {
                            throw new AssertionError("The channel selected callback of the first connection does not finish");
                        }
                        Thread.sleep(10);
                    }

                    FutureTask<Socket> secondServer = acceptAndOpenStream(serverSocket);
                    connection.connect();
                    secondSocket = secondServer.get(30, TimeUnit.SECONDS);

                    // The thread did not get the monitor while the connection was disconnected.
                    assertTrue(isBlockedBy(disconnectingThread, Thread.currentThread()));
                }

                // Wait until the thread got the monitor, and is done.
                awaitDisconnectPerformed(disconnectingThread);

                synchronized (connection) {
                    assertTrue(connection.isConnected());
                }
                assertEquals(1, connectionClosedCount.get());
            } finally {
                connection.instantShutdown();
                socket.close();
                if (secondSocket != null) {
                    secondSocket.close();
                }
            }
        }
    }

    /**
     * The disconnect which follows a closing stream element of the server is performed asynchronously. If the
     * connection got disconnected before it is performed, then it must not disconnect the connection once more.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void staleStreamCloseDoesNotDisconnectDisconnectedConnectionAgain() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            AtomicInteger connectionClosedCount = new AtomicInteger();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosedCount.incrementAndGet();
                }
            });
            connection.connect();
            Socket socket = server.get();
            try {
                final Thread disconnectingThread;
                // Holding the monitor of the connection keeps the thread which is going to perform the asynchronous
                // disconnect from proceeding, until the connection got disconnected.
                synchronized (connection) {
                    OutputStream outputStream = socket.getOutputStream();
                    outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();

                    // Wait until the thread which performs the asynchronous disconnect waits for the monitor.
                    disconnectingThread = awaitThreadBlockedBy(Thread.currentThread());

                    connection.disconnect();
                    assertFalse(connection.isConnected());
                    assertEquals(1, connectionClosedCount.get());
                }

                // Wait until the thread got the monitor, and is done.
                awaitDisconnectPerformed(disconnectingThread);

                synchronized (connection) {
                    assertFalse(connection.isConnected());
                }
                assertEquals(1, connectionClosedCount.get());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * If the server closes the XMPP stream on its own, then the connection is disconnected, without this being a
     * connection error.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamClosedByServerDisconnectsConnection() throws Exception {
        streamClosedByServerDisconnectsConnection(false);
    }

    /**
     * Like {@link #streamClosedByServerDisconnectsConnection()}, but the server additionally closes its direction of
     * the TCP connection right after it closed the XMPP stream. The connection must still close its stream.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamAndOutputClosedByServerDisconnectsConnection() throws Exception {
        streamClosedByServerDisconnectsConnection(true);
    }

    private static void streamClosedByServerDisconnectsConnection(boolean shutdownOutput) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            CompletableFuture<Boolean> connectionClosed = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosed.complete(true);
                }
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            connection.connect();
            // Use a reply timeout which is larger than the timeouts used below, so that this test fails if the
            // connection only proceeds because it ran into a timeout.
            connection.setReplyTimeout(120_000);
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                if (shutdownOutput) {
                    socket.shutdownOutput();
                }

                // The client is expected to close its stream too.
                String clientStreamClose = "</stream:stream>";
                byte[] received = new byte[clientStreamClose.length()];
                InputStream inputStream = socket.getInputStream();
                socket.setSoTimeout(30_000);
                int read = 0;
                while (read < received.length) {
                    int res = inputStream.read(received, read, received.length - read);
                    if (res < 0) {
                        break;
                    }
                    read += res;
                }
                assertEquals(clientStreamClose, new String(received, 0, read, StandardCharsets.UTF_8));
                socket.close();

                assertTrue(connectionClosed.get(30, TimeUnit.SECONDS));
                assertFalse(connection.isConnected());
                assertFalse(connectionClosedOnError.isDone());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * If the server resets the TCP connection right after it closed the XMPP stream, then the connection is not able to
     * send its closing stream element. The connection must not wait for the element to be sent, and this is not a
     * connection error either.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamClosedAndConnectionResetByServerDisconnectsConnection() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            CompletableFuture<Boolean> connectionClosed = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosed.complete(true);
                }
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            connection.connect();
            // Use a reply timeout which is larger than the timeout used below, so that this test fails if the
            // connection only proceeds because it ran into a timeout.
            connection.setReplyTimeout(120_000);
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                // Closing a socket with a linger timeout of zero resets the TCP connection.
                socket.setSoLinger(true, 0);
                socket.close();

                assertTrue(connectionClosed.get(30, TimeUnit.SECONDS));
                assertFalse(connection.isConnected());
                assertFalse(connectionClosedOnError.isDone());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * If the server closes its XMPP stream and then the TCP connection, while the outgoing queue is full because the
     * server stopped reading, then the threads which wait for space in the queue must be released, and the connection
     * must get disconnected. One of those threads is the one which disconnects the connection in response to the
     * server closing its stream: it sends the unavailable presence while it holds the monitor of the connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamClosedAndConnectionResetByServerWithFullOutgoingQueueDisconnectsConnection() throws Exception {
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

            ModularXmppClientToServerConnection connection = createConnectionWithAnonymousLogin(serverSocket);
            XmppTcpTransportModule tcpTransportModule = connection.getConnectionModuleFor(
                            XmppTcpTransportModuleDescriptor.class);
            AtomicInteger connectionClosedCount = new AtomicInteger();
            CompletableFuture<Boolean> connectionClosed = new CompletableFuture<>();
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosedCount.incrementAndGet();
                    connectionClosed.complete(true);
                }
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });

            FutureTask<Socket> server = acceptAndLogin(serverSocket);
            connection.connect();
            connection.login();
            Socket socket = server.get(30, TimeUnit.SECONDS);
            // Use a reply timeout which is larger than the timeouts used below, so that this test fails if the
            // connection only proceeds because it ran into a timeout.
            connection.setReplyTimeout(120_000);
            try {
                long bytesWrittenBeforeMessage = tcpTransportModule.getStats().totalBytesWritten;
                connection.sendStanza(largeMessage);
                waitUntilWriteStalled(tcpTransportModule, bytesWrittenBeforeMessage);

                // Fill the outgoing queue.
                for (int i = 0;; i++) {
                    if (i > 1000) {
                        throw new AssertionError("The outgoing queue does not get full");
                    }
                    try {
                        connection.sendStanzaNonBlocking(StanzaBuilder.buildMessage("queued-" + i).build());
                    } catch (SmackException.OutgoingQueueFullException e) {
                        break;
                    }
                }

                // A thread which waits for space in the queue.
                FutureTask<Exception> blockedSend = new FutureTask<>(() -> {
                    try {
                        connection.sendStanza(StanzaBuilder.buildMessage("blocked").build());
                        return null;
                    } catch (Exception e) {
                        return e;
                    }
                });
                Thread blockedSendThread = new Thread(blockedSend, "XmppTcpTransportModuleTest Blocked Send");
                blockedSendThread.setDaemon(true);
                blockedSendThread.start();
                awaitThreadWaitingWithin("sendStanza", "putIfNotShutdown");

                // The server closes its stream. The thread which disconnects the connection in response waits for
                // space in the queue too, as it sends the unavailable presence.
                OutputStream outputStream = socket.getOutputStream();
                outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
                awaitThreadWaitingWithin("disconnect", "putIfNotShutdown");

                // Closing a socket with a linger timeout of zero resets the TCP connection.
                socket.setSoLinger(true, 0);
                socket.close();

                Exception blockedSendException = blockedSend.get(30, TimeUnit.SECONDS);
                assertTrue(blockedSendException instanceof SmackException.NotConnectedException,
                                "Unexpected exception: " + blockedSendException);
                assertTrue(connectionClosed.get(30, TimeUnit.SECONDS));
                synchronized (connection) {
                    assertFalse(connection.isConnected());
                }
                assertEquals(1, connectionClosedCount.get());
                assertFalse(connectionClosedOnError.isDone());
            } finally {
                // Shutting the connection down requires its monitor, which is held by the disconnecting thread if
                // this test failed.
                if (connectionClosed.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * If the server answers the stream open with its closing stream element, and then resets the TCP connection, then
     * connect() must fail right away, instead of waiting for the stream features until the reply timeout expired.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void streamClosedAndConnectionResetByServerWhileConnectingFailsConnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            serverSocket.setSoTimeout(30_000);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // Use a reply timeout which is larger than the timeouts used below, so that this test fails if connect()
            // only returns because it ran into the reply timeout.
            connection.setReplyTimeout(120_000);

            FutureTask<Exception> connect = new FutureTask<>(() -> {
                try {
                    connection.connect();
                    return null;
                } catch (Exception e) {
                    return e;
                }
            });
            Thread connectThread = new Thread(connect, "XmppTcpTransportModuleTest Connect");
            connectThread.setDaemon(true);
            connectThread.start();

            Socket socket = serverSocket.accept();
            try {
                socket.setSoTimeout(30_000);
                readUntil(socket.getInputStream(), ">");
                String streamOpen = SERVER_STREAM_OPEN_AND_FEATURES.substring(0,
                                SERVER_STREAM_OPEN_AND_FEATURES.indexOf("<stream:features>"));
                OutputStream outputStream = socket.getOutputStream();
                outputStream.write((streamOpen + "</stream:stream>").getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                // Wait until the thread which disconnects the connection in response to the closing stream element
                // waits for the monitor of the connection, which is held by the thread which connects the connection.
                // This shows that the closing stream element was processed.
                awaitThreadBlockedBy(connectThread);

                // Closing a socket with a linger timeout of zero resets the TCP connection.
                socket.setSoLinger(true, 0);
                socket.close();

                Exception connectException = connect.get(30, TimeUnit.SECONDS);
                assertTrue(connectException instanceof SmackException.SmackWrappedException,
                                "Unexpected exception: " + connectException);
                assertTrue(connectException.getCause() instanceof IOException,
                                "Unexpected cause: " + connectException.getCause());
                assertFalse(connection.isConnected());
            } finally {
                // Shutting the connection down requires its monitor, which is held by the connecting thread if this
                // test failed.
                if (connect.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * Once the transport lost the connection after the server closed its stream, the unavailable presence can not be
     * sent any more. A disconnect() which is performed before the thread which disconnects the connection in response
     * to the server closing its stream got the monitor of the connection must disconnect the connection nevertheless.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    // The test holds the monitor of the connection while it disconnects it, hence a deadlock would block it forever.
    // It runs in a thread of its own, as with the default thread mode the timeout would only interrupt the test thread,
    // which does not end a wait for a monitor.
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void disconnectDisconnectsIfConnectionIsLostAfterServerClosedStream() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnectionWithAnonymousLogin(serverSocket);
            AtomicInteger connectionClosedCount = new AtomicInteger();
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosedCount.incrementAndGet();
                }
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });

            FutureTask<Socket> server = acceptAndLogin(serverSocket);
            connection.connect();
            connection.login();
            Socket socket = server.get(30, TimeUnit.SECONDS);
            // Use a reply timeout which is larger than the bound for disconnect() below, so that this test fails if
            // disconnect() only returns because it ran into a timeout.
            connection.setReplyTimeout(120_000);
            try {
                final Thread disconnectingThread;
                // Holding the monitor of the connection keeps the thread which is going to disconnect the connection
                // in response to the server closing its stream from proceeding.
                synchronized (connection) {
                    OutputStream outputStream = socket.getOutputStream();
                    outputStream.write("</stream:stream>".getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();

                    disconnectingThread = awaitThreadBlockedBy(Thread.currentThread());

                    // Closing a socket with a linger timeout of zero resets the TCP connection.
                    socket.setSoLinger(true, 0);
                    socket.close();

                    // Wait until the transport reported the loss of the connection, which shuts the outgoing queue
                    // down, so that nothing can be sent any more.
                    final long deadline = System.currentTimeMillis() + 30_000;
                    boolean outgoingQueueShutDown = false;
                    while (!outgoingQueueShutDown) {
                        try {
                            connection.sendStanzaNonBlocking(StanzaBuilder.buildMessage("probe").build());
                        } catch (SmackException.NotConnectedException e) {
                            outgoingQueueShutDown = true;
                        } catch (SmackException.OutgoingQueueFullException e) {
                            // Try again.
                        }
                        if (!outgoingQueueShutDown) {
                            if (System.currentTimeMillis() > deadline) {
                                throw new AssertionError("The loss of the connection was not reported");
                            }
                            Thread.sleep(10);
                        }
                    }

                    final long disconnectStart = System.nanoTime();
                    connection.disconnect();
                    assertFalse(connection.isConnected());
                    assertTrue(System.nanoTime() - disconnectStart < TimeUnit.SECONDS.toNanos(30),
                                    "disconnect() took too long");
                }

                // Wait until the thread got the monitor, and is done. It finds the connection disconnected.
                awaitDisconnectPerformed(disconnectingThread);

                synchronized (connection) {
                    assertFalse(connection.isConnected());
                }
                assertEquals(1, connectionClosedCount.get());
                assertFalse(connectionClosedOnError.isDone());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    static ModularXmppClientToServerConnection createConnectionWithAnonymousLogin(ServerSocket serverSocket)
                    throws IOException {
        ModularXmppClientToServerConnectionConfiguration configuration = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false)
                        .build();
        return new ModularXmppClientToServerConnection(configuration);
    }

    /**
     * Accept a connection, let the client authenticate with SASL ANONYMOUS and bind a resource. The server does not
     * read from the socket afterwards.
     *
     * @param serverSocket the server socket.
     * @return a future task returning the socket of the connection.
     */
    static FutureTask<Socket> acceptAndLogin(ServerSocket serverSocket) {
        final String streamOpen = SERVER_STREAM_OPEN_AND_FEATURES.substring(0,
                        SERVER_STREAM_OPEN_AND_FEATURES.indexOf("<stream:features>"));
        FutureTask<Socket> server = new FutureTask<>(() -> {
            Socket socket = serverSocket.accept();
            socket.setSoTimeout(30_000);
            InputStream inputStream = socket.getInputStream();
            OutputStream outputStream = socket.getOutputStream();

            readUntil(inputStream, ">");
            outputStream.write((streamOpen + "<stream:features><mechanisms xmlns='urn:ietf:params:xml:ns:xmpp-sasl'>"
                            + "<mechanism>ANONYMOUS</mechanism></mechanisms></stream:features>")
                            .getBytes(StandardCharsets.UTF_8));
            outputStream.flush();

            readUntil(inputStream, "<auth");
            String auth = readUntil(inputStream, ">");
            if (!auth.endsWith("/>")) {
                readUntil(inputStream, "</auth>");
            }
            outputStream.write("<success xmlns='urn:ietf:params:xml:ns:xmpp-sasl'/>".getBytes(StandardCharsets.UTF_8));
            outputStream.flush();

            readUntil(inputStream, "<stream:stream");
            readUntil(inputStream, ">");
            outputStream.write((streamOpen + "<stream:features><bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'/>"
                            + "</stream:features>").getBytes(StandardCharsets.UTF_8));
            outputStream.flush();

            String bindRequest = readUntil(inputStream, "</iq>");
            int idStart = bindRequest.indexOf(" id='") + " id='".length();
            String id = bindRequest.substring(idStart, bindRequest.indexOf('\'', idStart));
            outputStream.write(("<iq type='result' id='" + id + "'><bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'>"
                            + "<jid>alice@example.org/test</jid></bind></iq>").getBytes(StandardCharsets.UTF_8));
            outputStream.flush();

            socket.setSoTimeout(0);
            return socket;
        });
        Thread serverThread = new Thread(server, "XmppTcpTransportModuleTest Server");
        serverThread.setDaemon(true);
        serverThread.start();
        return server;
    }

    /**
     * Read from the given input stream until the given string was read. The test elements only consist of ASCII
     * characters.
     *
     * @param inputStream the input stream.
     * @param string the string to read until.
     * @return what was read, including the given string.
     * @throws IOException if an I/O error occurs, or if the input stream ends before the string was read.
     */
    static String readUntil(InputStream inputStream, String string) throws IOException {
        StringBuilder read = new StringBuilder();
        while (read.length() < string.length() || read.lastIndexOf(string) != read.length() - string.length()) {
            int b = inputStream.read();
            if (b < 0) {
                throw new IOException("Unexpected end of stream while waiting for '" + string + "', read: " + read);
            }
            read.append((char) b);
        }
        return read.toString();
    }

    /**
     * Wait until a thread waits, whose stack contains methods with all the given names.
     *
     * @param methodNames the names of the methods.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static void awaitThreadWaitingWithin(String... methodNames) throws InterruptedException {
        awaitThread(thread -> thread.getState() == Thread.State.WAITING && isWithin(thread, methodNames),
                        "No thread waits within " + Arrays.toString(methodNames));
    }

    /**
     * Wait until a thread, which is going to disconnect the connection, waits for a monitor held by the given thread.
     *
     * @param owner the thread that holds the monitor.
     * @return the thread that waits for the monitor.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static Thread awaitThreadBlockedBy(Thread owner) throws InterruptedException {
        return awaitThread(thread -> isBlockedBy(thread, owner), "No thread is waiting to disconnect the connection");
    }

    private static Thread awaitThread(Predicate<Thread> predicate, String errorMessage) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 30_000;
        while (true) {
            for (Thread thread : ThreadTestUtil.getAllThreads()) {
                if (predicate.test(thread)) {
                    return thread;
                }
            }
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError(errorMessage);
            }
            Thread.sleep(10);
        }
    }

    /**
     * Wait until the given thread is done with the disconnect it performs in response to the server closing its stream. Note
     * that it is not sufficient to wait until the thread is no longer blocked, as this is already the case for a virtual
     * thread before it got the monitor.
     *
     * @param thread the thread.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static void awaitDisconnectPerformed(Thread thread) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 30_000;
        while (Arrays.stream(thread.getStackTrace()).anyMatch(XmppTcpTransportModuleTest::isDisconnectAfterStreamClosed)) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("The thread which wanted to disconnect the connection is not done");
            }
            Thread.sleep(10);
        }
    }

    private static boolean isDisconnectAfterStreamClosed(StackTraceElement stackTraceElement) {
        return stackTraceElement.getClassName().equals(ModularXmppClientToServerConnection.class.getName())
                        && stackTraceElement.getMethodName().startsWith("lambda$onStreamClosed$");
    }

    private static boolean isBlockedBy(Thread thread, Thread owner) {
        if (thread.getState() != Thread.State.BLOCKED) {
            return false;
        }

        ThreadInfo threadInfo = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        if (threadInfo == null) {
            // This is a virtual thread, for which Java does not provide the owner of the monitor. Therefore, check that it is
            // the thread which wants to disconnect the connection. Or it is a platform thread that just terminated, in
            // which case it has no stack.
            StackTraceElement[] stackTrace = thread.getStackTrace();
            return stackTrace.length > 0 && isDisconnectAfterStreamClosed(stackTrace[0]);
        }
        return threadInfo.getLockOwnerId() == owner.getId();
    }

    private static boolean isWithin(Thread thread, String... methodNames) {
        Set<String> stackMethodNames = new HashSet<>();
        for (StackTraceElement stackTraceElement : thread.getStackTrace()) {
            stackMethodNames.add(stackTraceElement.getMethodName());
        }
        return stackMethodNames.containsAll(Arrays.asList(methodNames));
    }

    /**
     * A failed attempt to connect must leave the connection disconnected, so that it is possible to connect again.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsDisconnectedAfterFailedConnect() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            connection.setReplyTimeout(500);

            // A server which accepts the TCP connection, but never opens the stream.
            FutureTask<Socket> silentServer = new FutureTask<>(() -> serverSocket.accept());
            new Thread(silentServer, "XmppTcpTransportModuleTest Silent Server").start();
            assertThrows(SmackException.class, () -> connection.connect());
            silentServer.get().close();

            assertFalse(connection.isConnected());

            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            connection.setReplyTimeout(30_000);
            connection.connect();
            Socket socket = server.get();
            try {
                assertTrue(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * A login which fails before the server accepted the authentication must not change the fact that the connection
     * is still connected.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsStillConnectedAfterFailedLogin() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            connection.connect();
            Socket socket = server.get();
            try {
                startDraining(socket);

                // The server only announces PLAIN, which is not available here, hence the login fails before an
                // authentication request is sent. The reply timeout bounds the wait for the closing stream element of
                // the server when the connection is disconnected below.
                connection.setReplyTimeout(500);
                assertThrows(Exception.class, () -> connection.login());

                assertTrue(connection.isConnected());
                assertFalse(connection.isAuthenticated());

                connection.disconnect();
                assertFalse(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * If the login fails after the server accepted the authentication, for example because the server rejects the
     * request to bind a resource, then the connection is shut down. The server considers the stream as authenticated,
     * hence it can not be used for another attempt to log in.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsShutDownIfLoginFailsAfterAuthentication() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnectionWithAnonymousLogin(serverSocket);
            FutureTask<Void> login = new FutureTask<>(() -> {
                connection.connect();
                connection.login();
                return null;
            });
            Thread loginThread = new Thread(login, "XmppTcpTransportModuleTest Login");
            loginThread.setDaemon(true);
            loginThread.start();

            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                server.connectAndAuthenticate("<bind xmlns='" + ScriptedXmppServerStream.BIND_NAMESPACE + "'/>");
                String bindRequestId = server.expectBindRequest();
                server.send("<iq type='error' id='" + bindRequestId + "'><error type='cancel'>"
                                + "<conflict xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></error></iq>");

                ExecutionException exception = assertThrows(ExecutionException.class,
                                () -> login.get(30, TimeUnit.SECONDS));
                assertInstanceOf(XMPPErrorException.class, exception.getCause());
                assertFalse(connection.isConnected());
                assertFalse(connection.isAuthenticated());
                // The TCP connection of the stream, which the server considers authenticated, was closed.
                server.expectEndOfStream();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * Like {@link #connectionIsShutDownIfLoginFailsAfterAuthentication()}, but for an authentication with SASL2.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionIsShutDownIfLoginFailsAfterSasl2Authentication() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnectionWithAnonymousLogin(serverSocket);
            FutureTask<Void> login = new FutureTask<>(() -> {
                connection.connect();
                connection.login();
                return null;
            });
            Thread loginThread = new Thread(login, "XmppTcpTransportModuleTest Login");
            loginThread.setDaemon(true);
            loginThread.start();

            try (ScriptedXmppServerStream server = ScriptedXmppServerStream.accept(serverSocket)) {
                // The server does not offer to bind a resource inline, hence the client binds it after the
                // authentication, like it does after an authentication with SASL.
                server.openStream("<authentication xmlns='urn:xmpp:sasl:2'><mechanism>ANONYMOUS</mechanism>"
                                + "</authentication>");
                server.expect("<authenticate xmlns='urn:xmpp:sasl:2' mechanism='ANONYMOUS'>.*?</authenticate>");
                server.send("<success xmlns='urn:xmpp:sasl:2'>"
                                + "<authorization-identifier>alice@example.org</authorization-identifier></success>"
                                + "<stream:features><bind xmlns='" + ScriptedXmppServerStream.BIND_NAMESPACE + "'/>"
                                + "</stream:features>");
                String bindRequestId = server.expectBindRequest();
                server.send("<iq type='error' id='" + bindRequestId + "'><error type='cancel'>"
                                + "<conflict xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></error></iq>");

                ExecutionException exception = assertThrows(ExecutionException.class,
                                () -> login.get(30, TimeUnit.SECONDS));
                assertInstanceOf(XMPPErrorException.class, exception.getCause());
                assertFalse(connection.isConnected());
                assertFalse(connection.isAuthenticated());
                // The TCP connection of the stream, which the server considers authenticated, was closed.
                server.expectEndOfStream();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The thread which establishes TLS, and which holds the monitor of the connection while doing so, must not wait
     * for the lock of the channel selected callback. A reactor thread which reports a connection error holds this lock
     * while it waits for the monitor of the connection, in order to shut the connection down. This was, for example,
     * a deadlock if the server closed the connection right after it sent the 'proceed' element: the reactor thread
     * which processed the element also noticed the closed connection, while the connecting thread was about to
     * initiate the TLS handshake.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectionLossAfterTlsProceedDoesNotDeadlock() throws Exception {
        final String tlsNamespace = "urn:ietf:params:xml:ns:xmpp-tls";
        final String streamOpenAndFeatures = "<stream:stream xmlns='jabber:client'"
                        + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>"
                        + "<stream:features><starttls xmlns='" + tlsNamespace + "'><required/></starttls></stream:features>";

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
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

                        String response = tag == 0 ? streamOpenAndFeatures : "<proceed xmlns='" + tlsNamespace + "'/>";
                        outputStream.write(response.getBytes(StandardCharsets.UTF_8));
                        outputStream.flush();
                    }
                    // The connection is closed right after 'proceed' was sent.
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
                server.get(30, TimeUnit.SECONDS);
                // The attempt to connect fails, but it returns.
                Exception exception = connect.get(30, TimeUnit.SECONDS);
                assertInstanceOf(SmackException.class, exception);
                assertFalse(connection.isConnected());
            } finally {
                // Note that the connection can not be shut down in case of a deadlock, as this requires its monitor.
                if (connect.isDone()) {
                    connection.instantShutdown();
                }
            }
        }
    }

    /**
     * The thread which performs the channel selected callback waits for the stanza listeners, while it holds the lock
     * of the callback. And such a listener may require the monitor of the connection. If the thread which holds this
     * monitor shuts the connection down and connects again, then it must not wait for the lock of the callback, as
     * the listener would never return. Instead, connect() releases the monitor until the listener returned and the
     * callback finished.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectSucceedsIfListenerOfPreviousConnectionRequiresMonitor() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // connect() waits at most for the reply timeout, which must not elapse during this test.
            connection.setReplyTimeout(120_000);
            CompletableFuture<Thread> listenerThread = new CompletableFuture<>();
            CompletableFuture<Boolean> listenerGotMonitor = new CompletableFuture<>();
            connection.addStanzaListener(stanza -> {
                listenerThread.complete(Thread.currentThread());
                synchronized (connection) {
                    listenerGotMonitor.complete(true);
                }
            }, StanzaTypeFilter.MESSAGE);
            connection.connect();
            Socket socket = server.get();

            FutureTask<String> reconnect = new FutureTask<>(() -> {
                synchronized (connection) {
                    OutputStream outputStream = socket.getOutputStream();
                    String message = "<message from='example.org'><body>Hi</body></message>";
                    outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                    // The listener waits for the monitor of the connection, and the thread which performs the
                    // callback waits for the listener.
                    awaitBlocked(listenerThread.get(30, TimeUnit.SECONDS), null);

                    connection.instantShutdown();
                    FutureTask<String> secondServer = acceptAndReturnStartOfStream(serverSocket);
                    connection.connect();
                    return secondServer.get(30, TimeUnit.SECONDS);
                }
            });
            // This is a daemon thread, as it would never terminate in case of a deadlock.
            Thread reconnectThread = new Thread(reconnect, "XmppTcpTransportModuleTest Reconnect");
            reconnectThread.setDaemon(true);
            reconnectThread.start();
            try {
                assertEquals("<stream", reconnect.get(60, TimeUnit.SECONDS));
                assertTrue(listenerGotMonitor.isDone());
                assertTrue(connection.isConnected());
            } finally {
                // See reconnectDoesNotDeadlockWithCallbackReportingConnectionError() regarding a deadlock.
                if (reconnect.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * A stanza listener which connects the connection again waits for the thread which performs the channel selected
     * callback, which in turn waits for the listener. connect() must give up after the reply timeout, without having
     * changed anything, so that the listener returns and the connection can be connected afterwards.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectFailsWhileCallbackOfPreviousConnectionDoesNotFinish() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> listenerResult = new CompletableFuture<>();
            connection.addStanzaListener(stanza -> {
                connection.instantShutdown();
                // The time connect() waits for the callback, which does not finish before this listener returned.
                connection.setReplyTimeout(1000);
                try {
                    connection.connect();
                    listenerResult.complete(null);
                } catch (Exception e) {
                    listenerResult.complete(e);
                }
            }, StanzaTypeFilter.MESSAGE);
            connection.connect();
            Socket socket = server.get();
            try {
                OutputStream outputStream = socket.getOutputStream();
                String message = "<message from='example.org'><body>Hi</body></message>";
                outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                Exception exception = listenerResult.get(30, TimeUnit.SECONDS);
                assertInstanceOf(IOException.class, exception);
                assertTrue(exception.getMessage().contains("previous connection is still being processed"),
                                exception.getMessage());
                assertFalse(connection.isConnected());

                // Once the listener returned, the callback finishes and the connection can be connected again.
                connection.setReplyTimeout(30_000);
                FutureTask<String> secondServer = acceptAndReturnStartOfStream(serverSocket);
                connection.connect();
                assertEquals("<stream", secondServer.get(30, TimeUnit.SECONDS));
                assertTrue(connection.isConnected());
            } finally {
                // If the listener did not return, then it is caught in a deadlock while it holds the monitor of the
                // connection. See reconnectDoesNotDeadlockWithCallbackReportingConnectionError() regarding this.
                if (listenerResult.isDone()) {
                    connection.instantShutdown();
                }
                socket.close();
            }
        }
    }

    /**
     * If the connection is connected by the thread which performs the channel selected callback, for example by a
     * stanza filter, then the attempt must fail: the state of the stream, which the callback is working with, can not
     * be reset for the new connection. The TCP connection which was established by the attempt is closed again, and
     * the connection can be connected once the callback finished.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectFailsIfInvokedByThreadPerformingTheCallback() throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<Socket> server = acceptAndOpenStream(serverSocket);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> filterResult = new CompletableFuture<>();
            AtomicInteger filterInvocations = new AtomicInteger();
            // Stanza filters are invoked by the thread which reads from the connection, within the channel selected
            // callback.
            connection.addAsyncStanzaListener(stanza -> { }, stanza -> {
                if (filterInvocations.incrementAndGet() > 1) {
                    return false;
                }
                connection.instantShutdown();
                try {
                    connection.connect();
                    filterResult.complete(null);
                } catch (Exception e) {
                    filterResult.complete(e);
                }
                return false;
            });
            connection.connect();
            Socket socket = server.get();
            // The server side of the TCP connection which is established by the attempt of the filter.
            FutureTask<Socket> secondServer = new FutureTask<>(() -> serverSocket.accept());
            new Thread(secondServer, "XmppTcpTransportModuleTest Server").start();
            Socket secondSocket = null;
            try {
                OutputStream outputStream = socket.getOutputStream();
                String message = "<message from='example.org'><body>Hi</body></message>";
                outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();

                Exception exception = filterResult.get(30, TimeUnit.SECONDS);
                assertInstanceOf(IOException.class, exception);
                assertTrue(exception.getMessage().contains("channel selected callback"), exception.getMessage());
                assertFalse(connection.isConnected());

                // The attempt got as far as establishing the TCP connection, which it closed again.
                secondSocket = secondServer.get(30, TimeUnit.SECONDS);
                secondSocket.setSoTimeout(30_000);
                assertEquals(-1, secondSocket.getInputStream().read());

                FutureTask<String> thirdServer = acceptAndReturnStartOfStream(serverSocket);
                connection.connect();
                assertEquals("<stream", thirdServer.get(30, TimeUnit.SECONDS));
                assertTrue(connection.isConnected());
            } finally {
                connection.instantShutdown();
                socket.close();
                if (secondSocket != null) {
                    secondSocket.close();
                }
            }
        }
    }

    /**
     * What the transport reads from the socket at once may consist of multiple TLS records, of which the last one may
     * be incomplete. The data of the complete records must not get lost in this case.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void dataOfCompleteTlsRecordIsNotLostIfFollowedByIncompleteRecord() throws Exception {
        final SSLContext serverSslContext = ServerSslContext.create();

        // The socket of the server, below its TLS layer.
        final HoldBackSocket plainSocket = new HoldBackSocket();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()) {
            @Override
            public Socket accept() throws IOException {
                implAccept(plainSocket);
                return plainSocket;
            }
        }) {
            FutureTask<SSLSocket> server = acceptAndEstablishTls(serverSocket, serverSslContext);

            ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = ModularXmppClientToServerConnectionConfiguration.builder()
                            .setXmppAddressAndPassword("alice@example.org", "secret")
                            .setHostAddress(serverSocket.getInetAddress())
                            .setPort(serverSocket.getLocalPort())
                            .setSecurityMode(SecurityMode.required);
            TLSUtils.acceptAllCertificates(configurationBuilder);
            TLSUtils.disableHostnameVerificationForTlsCertificates(configurationBuilder);
            ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(
                            configurationBuilder.build());
            StanzaCollector collector = connection.createStanzaCollector(StanzaTypeFilter.MESSAGE);

            connection.connect();
            SSLSocket socket = server.get(30, TimeUnit.SECONDS);
            try {
                assertTrue(connection.isSecureConnection());

                // Every write of the server results in a TLS record of its own. The records of two messages are held
                // back, so that the test decides how they reach the client.
                OutputStream outputStream = socket.getOutputStream();
                plainSocket.holdBack();
                for (String id : new String[] { "first", "second" }) {
                    String message = "<message from='example.org' id='" + id + "'><body>Hi</body></message>";
                    outputStream.write(message.getBytes(StandardCharsets.UTF_8));
                    outputStream.flush();
                }
                byte[] records = plainSocket.stopHoldingBack();
                // The length of a TLS record is in bytes 3 and 4 of its five byte header.
                int firstRecordLength = 5 + (((records[3] & 0xff) << 8) | (records[4] & 0xff));
                assertTrue(firstRecordLength < records.length - 1, "The messages are not in records of their own");

                // One write puts the complete record and the incomplete one into the same read of the client.
                OutputStream networkOutputStream = plainSocket.getOutputStream();
                networkOutputStream.write(records, 0, records.length - 1);
                networkOutputStream.flush();
                Stanza first = collector.nextResult(30_000);
                assertNotNull(first);
                assertEquals("first", first.getStanzaId());

                // The last byte is only sent after the first message arrived, as otherwise both writes could end up in
                // the same read.
                networkOutputStream.write(records, records.length - 1, 1);
                networkOutputStream.flush();
                Stanza second = collector.nextResult(30_000);
                assertNotNull(second);
                assertEquals("second", second.getStanzaId());
            } finally {
                collector.cancel();
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    /**
     * Retrieving the statistics must not block while the monitor of the connection is held, which is the case while the
     * connection is connecting. In this test, the server accepts the TCP connection, but never opens its stream.
     *
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if a concurrently executed task failed.
     * @throws TimeoutException if a concurrently executed task did not finish in time.
     */
    @Test
    public void getStatsDoesNotBlockWhileConnecting()
                    throws IOException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            serverSocket.setSoTimeout(30_000);
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            // Ensure that connect() still holds the monitor when the statistics are retrieved.
            connection.setReplyTimeout(120_000);
            FutureTask<Void> connect = new FutureTask<>(() -> {
                connection.connect();
                return null;
            });
            Thread connectThread = new Thread(connect, "XmppTcpTransportModuleTest Connect");
            connectThread.setDaemon(true);
            connectThread.start();
            try (Socket socket = serverSocket.accept()) {
                socket.setSoTimeout(30_000);
                // The client now waits for the stream features.
                consumeTag(socket.getInputStream());

                ModularXmppClientToServerConnection.Stats stats = getStatsFromOtherThread(connection);
                assertNotNull(stats.transportsStats.get(XmppTcpTransportModuleDescriptor.class));
                assertFalse(connect.isDone());
            } finally {
                connectThread.interrupt();
                connectThread.join(30_000);
            }
            assertFalse(connectThread.isAlive());
        }
    }

    /**
     * The statistics include those of the filters, like TLS, of the current connection, or of the previous one if the
     * connection is disconnected. Neither requires the monitor of the connection.
     *
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws IOException if an I/O error occurs.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if a concurrently executed task failed.
     * @throws TimeoutException if a concurrently executed task did not finish in time.
     * @throws GeneralSecurityException if the certificate of the server can not be used.
     */
    @Test
    public void getStatsIncludesFilterStatsWhileConnectedAndDisconnected()
                    throws SmackException, IOException, XMPPException, InterruptedException, ExecutionException,
                    TimeoutException, GeneralSecurityException {
        final SSLContext serverSslContext = ServerSslContext.create();
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<SSLSocket> server = acceptAndEstablishTls(serverSocket, serverSslContext);

            ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = ModularXmppClientToServerConnectionConfiguration.builder()
                            .setXmppAddressAndPassword("alice@example.org", "secret")
                            .setHostAddress(serverSocket.getInetAddress())
                            .setPort(serverSocket.getLocalPort())
                            .setSecurityMode(SecurityMode.required);
            TLSUtils.acceptAllCertificates(configurationBuilder);
            TLSUtils.disableHostnameVerificationForTlsCertificates(configurationBuilder);
            ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(
                            configurationBuilder.build());
            assertTrue(connection.getStats().filtersStats.isEmpty());

            connection.connect();
            SSLSocket socket = server.get(30, TimeUnit.SECONDS);
            try {
                synchronized (connection) {
                    assertEquals(1, getStatsFromOtherThread(connection).filtersStats.size());

                    connection.instantShutdown();
                    assertFalse(connection.isConnected());
                    assertEquals(1, getStatsFromOtherThread(connection).filtersStats.size());
                }
            } finally {
                connection.instantShutdown();
                socket.close();
            }
        }
    }

    private static ModularXmppClientToServerConnection.Stats getStatsFromOtherThread(
                    ModularXmppClientToServerConnection connection)
                    throws InterruptedException, ExecutionException, TimeoutException {
        FutureTask<ModularXmppClientToServerConnection.Stats> getStats = new FutureTask<>(connection::getStats);
        Thread getStatsThread = new Thread(getStats, "XmppTcpTransportModuleTest Get Stats");
        getStatsThread.setDaemon(true);
        getStatsThread.start();
        return getStats.get(10, TimeUnit.SECONDS);
    }

    /**
     * A certificate which is trusted, but which was not issued for the XMPP service domain, must not be accepted. In
     * this case, nothing must be sent over the connection, in particular no credentials.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void connectFailsIfHostnameVerificationFails() throws Exception {
        final SSLContext serverSslContext = ServerSslContext.create();

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<SSLSocket> server = acceptAndEstablishTls(serverSocket, serverSslContext);

            final List<String> verifiedHostnames = new CopyOnWriteArrayList<>();
            ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder = ModularXmppClientToServerConnectionConfiguration.builder()
                            .setXmppAddressAndPassword("alice@b\u00fccher.example", "secret")
                            .setHostAddress(serverSocket.getInetAddress())
                            .setPort(serverSocket.getLocalPort())
                            .setSecurityMode(SecurityMode.required)
                            .setHostnameVerifier((hostname, sslSession) -> {
                                verifiedHostnames.add(hostname);
                                return false;
                            });
            TLSUtils.acceptAllCertificates(configurationBuilder);
            ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(
                            configurationBuilder.build());

            try {
                SmackException.SmackCertificateException exception = assertThrows(
                                SmackException.SmackCertificateException.class, () -> connection.connect());
                // The message has to name the reason, as it is often the only thing that is shown to the user.
                final String reason = exception.getCertificateException().getMessage();
                assertTrue(reason.contains("b\u00fccher.example"), reason);
                assertEquals("The certificate of the server was not accepted: " + reason, exception.getMessage());
                // The verifier is passed the ASCII Compatible Encoding of the domain, as used by certificates.
                assertEquals(Collections.singletonList("xn--bcher-kva.example"), verifiedHostnames);
                assertFalse(connection.isConnected());
                assertFalse(connection.isSecureConnection());

                // The server waits for the stream open of the client after the TLS handshake, which it never gets.
                ExecutionException serverException = assertThrows(ExecutionException.class,
                                () -> server.get(30, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, serverException.getCause());
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * A socket which holds back what is written to it, while it is told to do so.
     */
    private static final class HoldBackSocket extends Socket {
        private final ByteArrayOutputStream heldBackData = new ByteArrayOutputStream();
        private volatile boolean holdBack;
        private OutputStream outputStream;

        @Override
        public synchronized OutputStream getOutputStream() throws IOException {
            // Note that the output stream of the socket is only available once the socket is connected.
            if (outputStream == null) {
                final OutputStream socketOutputStream = super.getOutputStream();
                outputStream = new OutputStream() {
                    @Override
                    public void write(int b) throws IOException {
                        write(new byte[] { (byte) b }, 0, 1);
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        if (holdBack) {
                            synchronized (heldBackData) {
                                heldBackData.write(b, off, len);
                            }
                            return;
                        }
                        socketOutputStream.write(b, off, len);
                    }

                    @Override
                    public void flush() throws IOException {
                        if (!holdBack) {
                            socketOutputStream.flush();
                        }
                    }
                };
            }
            return outputStream;
        }

        private void holdBack() {
            holdBack = true;
        }

        private byte[] stopHoldingBack() {
            holdBack = false;
            synchronized (heldBackData) {
                byte[] data = heldBackData.toByteArray();
                heldBackData.reset();
                return data;
            }
        }
    }

    /**
     * Accept a connection, establish TLS via STARTTLS and open the stream.
     *
     * @param serverSocket the server socket.
     * @param sslContext the SSL context of the server.
     * @return a future task returning the socket of the connection.
     */
    private static FutureTask<SSLSocket> acceptAndEstablishTls(ServerSocket serverSocket, SSLContext sslContext) {
        final String tlsNamespace = "urn:ietf:params:xml:ns:xmpp-tls";
        final String streamOpen = "<stream:stream xmlns='jabber:client'"
                        + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>";

        FutureTask<SSLSocket> server = new FutureTask<>(() -> {
            Socket plainSocket = serverSocket.accept();
            // Consume the stream open of the client, then the 'starttls' element. Both consist of a single tag.
            consumeTag(plainSocket.getInputStream());
            OutputStream plainOutputStream = plainSocket.getOutputStream();
            String response = streamOpen + "<stream:features><starttls xmlns='" + tlsNamespace
                            + "'><required/></starttls></stream:features>";
            plainOutputStream.write(response.getBytes(StandardCharsets.UTF_8));
            plainOutputStream.flush();
            consumeTag(plainSocket.getInputStream());
            response = "<proceed xmlns='" + tlsNamespace + "'/>";
            plainOutputStream.write(response.getBytes(StandardCharsets.UTF_8));
            plainOutputStream.flush();

            SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket(plainSocket,
                            plainSocket.getInetAddress().getHostAddress(), plainSocket.getPort(), true);
            socket.setUseClientMode(false);
            socket.startHandshake();

            // Consume the stream open of the client, which is the first thing it sends via TLS.
            consumeTag(socket.getInputStream());
            OutputStream outputStream = socket.getOutputStream();
            outputStream.write(SERVER_STREAM_OPEN_AND_FEATURES.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
            return socket;
        });
        new Thread(server, "XmppTcpTransportModuleTest Server").start();
        return server;
    }

    private static void consumeTag(InputStream inputStream) throws IOException {
        int b;
        do {
            b = inputStream.read();
            if (b < 0) {
                throw new IOException("Unexpected end of stream");
            }
        } while (b != '>');
    }

    /**
     * Wait until the transport started to write, but is no longer able to write because the server does not read.
     *
     * @param tcpTransportModule the TCP transport module.
     * @param initialBytesWritten the number of bytes the transport had written before the write of interest.
     * @return the total number of bytes written by the transport.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    private static long waitUntilWriteStalled(XmppTcpTransportModule tcpTransportModule, long initialBytesWritten)
                    throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 30_000;
        long bytesWritten = initialBytesWritten;
        int unchangedCount = 0;
        while (bytesWritten == initialBytesWritten || unchangedCount < 10) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("The write did not start or did not stall");
            }
            Thread.sleep(50);
            long newBytesWritten = tcpTransportModule.getStats().totalBytesWritten;
            if (newBytesWritten == bytesWritten) {
                unchangedCount++;
            } else {
                unchangedCount = 0;
                bytesWritten = newBytesWritten;
            }
        }
        return bytesWritten;
    }

    /**
     * Accept a connection and return the first bytes send by the client. If those are the begin of a stream open tag,
     * then the stream is opened, otherwise the socket is closed.
     *
     * @param serverSocket the server socket.
     * @return a future task returning the first bytes send by the client.
     */
    static FutureTask<String> acceptAndReturnStartOfStream(ServerSocket serverSocket) {
        final String expectedStartOfStream = "<stream";
        FutureTask<String> server = new FutureTask<>(() -> {
            Socket socket = serverSocket.accept();
            InputStream inputStream = socket.getInputStream();

            byte[] startOfStreamBytes = new byte[expectedStartOfStream.length()];
            int read = 0;
            while (read < startOfStreamBytes.length) {
                int res = inputStream.read(startOfStreamBytes, read, startOfStreamBytes.length - read);
                if (res < 0) {
                    throw new IOException("Unexpected end of stream");
                }
                read += res;
            }
            String startOfStream = new String(startOfStreamBytes, StandardCharsets.UTF_8);
            if (!startOfStream.equals(expectedStartOfStream)) {
                socket.close();
                return startOfStream;
            }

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
            startDraining(socket);
            return startOfStream;
        });
        new Thread(server, "XmppTcpTransportModuleTest Server").start();
        return server;
    }

    static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket) throws IOException {
        ModularXmppClientToServerConnectionConfiguration configuration = ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppAddressAndPassword("alice@example.org", "secret")
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .build();
        return new ModularXmppClientToServerConnection(configuration);
    }

    static FutureTask<Socket> acceptAndOpenStream(ServerSocket serverSocket) {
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

    static void startDraining(Socket socket) {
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
