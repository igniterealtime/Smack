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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ServerSocketFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.test.util.Whitebox;
import org.jivesoftware.smack.util.TLSUtils;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.stringprep.XmppStringprepException;

/**
 * Tests that a {@link XMPPTCPConnection} can be shut down if the server does not read any more, so that the writer thread is
 * blocked and the queue of outgoing elements is full.
 */
// A connection which can not be shut down would otherwise block a test forever.
@Timeout(120)
public class XMPPTCPConnectionStalledServerTest extends SmackTestSuite {

    /**
     * Large enough so that a full queue exceeds the buffers of the sockets.
     */
    private static final String BODY = createBody();

    private enum Mode {
        STARTTLS,
        STARTTLS_RESUMABLE,
        /**
         * The configured socket factory creates TLS sockets.
         */
        DIRECT_TLS,
    }

    private interface StalledConnectionTest {
        void run(XMPPTCPConnection connection, ScriptedServerConnection server)
                        throws IOException, InterruptedException, ExecutionException, TimeoutException;
    }

    @ParameterizedTest
    @EnumSource
    public void instantShutdownDoesNotWaitForServer(Mode mode) throws SmackException, XMPPException, IOException, InterruptedException,
                    ExecutionException, TimeoutException, GeneralSecurityException {
        runWithStalledConnection(mode, (connection, server) -> {
            // Longer than the time after which the test fails.
            connection.setReplyTimeout(60_000);
            run(() -> connection.instantShutdown()).get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
        });
    }

    @ParameterizedTest
    @EnumSource
    public void disconnectDoesNotWaitForeverForServer(Mode mode) throws SmackException, XMPPException, IOException, InterruptedException,
                    ExecutionException, TimeoutException, GeneralSecurityException {
        runWithStalledConnection(mode, (connection, server) -> {
            connection.setReplyTimeout(1000);
            run(() -> connection.disconnect()).get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
        });
    }

    /**
     * While disconnect() waits, it holds the monitor of the connection, which is required to shut the connection down.
     *
     * @param mode the mode.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the test is interrupted.
     * @throws ExecutionException if an action failed.
     * @throws TimeoutException if an action did not finish in time.
     * @throws GeneralSecurityException if the certificate of the server can not be created.
     */
    @ParameterizedTest
    @EnumSource
    public void instantShutdownAbortsDisconnect(Mode mode) throws SmackException, XMPPException, IOException, InterruptedException,
                    ExecutionException, TimeoutException, GeneralSecurityException {
        runWithStalledConnection(mode, (connection, server) -> {
            connection.setReplyTimeout(60_000);
            FutureTask<Void> disconnect = run(() -> connection.disconnect());
            // Give disconnect() the time to acquire the monitor.
            assertThrows(TimeoutException.class, () -> disconnect.get(500, TimeUnit.MILLISECONDS));

            run(() -> connection.instantShutdown()).get(20, TimeUnit.SECONDS);
            disconnect.get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
        });
    }

    /**
     * If the connection breaks while disconnect() waits, then the thread that reports the error needs the monitor which
     * disconnect() holds. The connection was closed on request of the application, so the listeners have to be told so, as
     * otherwise the connection would be reconnected.
     *
     * @param mode the mode.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the test is interrupted.
     * @throws ExecutionException if an action failed.
     * @throws TimeoutException if an action did not finish in time.
     * @throws GeneralSecurityException if the certificate of the server can not be created.
     */
    @ParameterizedTest
    @EnumSource
    public void disconnectReturnsIfConnectionBreaks(Mode mode) throws SmackException, XMPPException, IOException, InterruptedException,
                    ExecutionException, TimeoutException, GeneralSecurityException {
        runWithStalledConnection(mode, (connection, server) -> {
            connection.setReplyTimeout(60_000);
            AtomicInteger closed = new AtomicInteger();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    closed.incrementAndGet();
                }
            });
            FutureTask<Void> disconnect = run(() -> connection.disconnect());
            assertThrows(TimeoutException.class, () -> disconnect.get(500, TimeUnit.MILLISECONDS));

            server.close();
            disconnect.get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
            assertFalse(connection.isDisconnectedButSmResumptionPossible());
            assertTrue(closed.get() > 0, "The listeners were not told that the connection was closed");
        });
    }

    /**
     * If the connection breaks after disconnect() sent the closing stream tag, then the server can not answer it any more.
     *
     * @param mode the mode.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the test is interrupted.
     * @throws ExecutionException if an action failed.
     * @throws TimeoutException if an action did not finish in time.
     * @throws GeneralSecurityException if the certificate of the server can not be created.
     */
    @ParameterizedTest
    @EnumSource
    public void disconnectDoesNotWaitForClosingStreamTagOfBrokenConnection(Mode mode) throws SmackException, XMPPException,
                    IOException, InterruptedException, ExecutionException, TimeoutException, GeneralSecurityException {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = createServerSocket(sslContext, mode)) {
            XMPPTCPConnection connection = createConnection(serverSocket, mode);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                login(s, sslContext, mode);
                s.expect("</stream:stream>");
                s.close();
            });
            connection.connect();
            connection.login();

            connection.setReplyTimeout(60_000);
            run(() -> connection.disconnect()).get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
            server.get(20, TimeUnit.SECONDS);
        }
    }

    /**
     * If the configured socket factory creates TLS sockets, then closing the socket blocks if there is no space left in the send
     * buffer, even if the writer thread is already finished.
     *
     * @param aborted if disconnect() is aborted by instantShutdown(), instead of waiting for the reply timeout.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws IOException if an I/O error occurs.
     * @throws InterruptedException if the test is interrupted.
     * @throws ExecutionException if an action failed.
     * @throws TimeoutException if an action did not finish in time.
     * @throws GeneralSecurityException if the certificate of the server can not be created.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void disconnectDoesNotWaitForeverToSendCloseNotify(boolean aborted) throws SmackException, XMPPException, IOException,
                    InterruptedException, ExecutionException, TimeoutException, GeneralSecurityException {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = createServerSocket(sslContext, Mode.STARTTLS);
                        ServerSocket tlsServerSocket = createServerSocket(sslContext, Mode.DIRECT_TLS)) {
            XMPPTCPConnection connection = createConnection(serverSocket, Mode.STARTTLS);
            // The server never closes its stream.
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                            ScriptedServerConnection::loginWithoutSm);
            connection.connect();
            connection.login();

            server.get(30, TimeUnit.SECONDS);

            // It is not possible to fill the send buffer in a way that the writer thread is able to finish. Hence use another
            // socket, where writing blocks, for what happens after it finished.
            Socket originalSocket = Whitebox.getInternalState(connection, "tcpSocket", Socket.class);
            StallingSocket stallingSocket = new StallingSocket(tlsServerSocket, originalSocket);
            SSLSocket tlsSocket = createTlsSocket(stallingSocket, tlsServerSocket);
            stallingSocket.stalled = true;
            Whitebox.setInternalState(connection, "tcpSocket", tlsSocket);
            Whitebox.setInternalState(connection, "socket", tlsSocket);

            connection.setReplyTimeout(aborted ? 60_000 : 1000);
            FutureTask<Void> disconnect = run(() -> connection.disconnect());
            if (aborted) {
                assertThrows(TimeoutException.class, () -> disconnect.get(500, TimeUnit.MILLISECONDS));
                run(() -> connection.instantShutdown()).get(20, TimeUnit.SECONDS);
            }
            disconnect.get(20, TimeUnit.SECONDS);
            assertFalse(connection.isConnected());
            assertTrue(stallingSocket.isClosed());
        }
    }

    /**
     * A TCP socket where writing blocks until it is closed, as if there is no space left in the send buffer.
     */
    private static final class StallingSocket extends Socket {
        private final CountDownLatch closed = new CountDownLatch(1);
        private final Socket replacedSocket;
        private volatile boolean stalled;

        private StallingSocket(ServerSocket serverSocket, Socket replacedSocket) throws IOException {
            super(serverSocket.getInetAddress(), serverSocket.getLocalPort());
            this.replacedSocket = replacedSocket;
        }

        @Override
        public OutputStream getOutputStream() throws IOException {
            return new FilterOutputStream(super.getOutputStream()) {
                @Override
                public void write(byte[] data, int offset, int length) throws IOException {
                    if (stalled) {
                        try {
                            closed.await();
                        } catch (InterruptedException e) {
                            throw new InterruptedIOException();
                        }
                        throw new SocketException("Socket closed");
                    }
                    out.write(data, offset, length);
                }
            };
        }

        @Override
        public synchronized void close() throws IOException {
            closed.countDown();
            super.close();
            // The reader thread still uses the replaced socket.
            replacedSocket.close();
        }
    }

    private static SSLSocket createTlsSocket(Socket tcpSocket, ServerSocket tlsServerSocket) throws IOException,
                    GeneralSecurityException, InterruptedException, ExecutionException, TimeoutException {
        FutureTask<Void> server = run(() -> tlsServerSocket.accept().getInputStream().read());
        SSLSocket tlsSocket = (SSLSocket) createClientSslContext().getSocketFactory().createSocket(tcpSocket, "localhost",
                        tcpSocket.getPort(), true);
        tlsSocket.startHandshake();
        tlsSocket.getOutputStream().write(' ');
        server.get(20, TimeUnit.SECONDS);
        return tlsSocket;
    }

    private static SSLContext createClientSslContext() throws GeneralSecurityException {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[] { TLSUtils.ACCEPT_ALL_TRUST_MANAGER }, null);
        return sslContext;
    }

    private interface Action {
        void run() throws SmackException, XMPPException, IOException, InterruptedException;
    }

    private static FutureTask<Void> run(Action action) {
        FutureTask<Void> task = new FutureTask<>(() -> {
            action.run();
            return null;
        });
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private static void runWithStalledConnection(Mode mode, StalledConnectionTest test) throws SmackException, XMPPException,
                    IOException, InterruptedException, ExecutionException, TimeoutException, GeneralSecurityException {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        try (ServerSocket serverSocket = createServerSocket(sslContext, mode)) {
            XMPPTCPConnection connection = createConnection(serverSocket, mode);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                            s -> login(s, sslContext, mode));
            connection.connect();
            connection.login();
            try (ScriptedServerConnection serverConnection = server.get(30, TimeUnit.SECONDS)) {
                FutureTask<Void> sender = run(() -> {
                    while (true) {
                        Message message = connection.getStanzaFactory().buildMessageStanza()
                                        .to("bob@example.org")
                                        .setBody(BODY)
                                        .build();
                        connection.sendStanza(message);
                    }
                });
                awaitFullQueue(connection);

                test.run(connection, serverConnection);

                // The blocked sender is woken up.
                ExecutionException senderException = assertThrows(ExecutionException.class,
                                () -> sender.get(20, TimeUnit.SECONDS));
                if (!connection.isDisconnectedButSmResumptionPossible()) {
                    assertInstanceOf(NotConnectedException.class, senderException.getCause());
                }
            }
        }
    }

    private static ServerSocket createServerSocket(SSLContext sslContext, Mode mode) throws IOException {
        final ServerSocketFactory serverSocketFactory = mode == Mode.DIRECT_TLS ? sslContext.getServerSocketFactory()
                        : ServerSocketFactory.getDefault();
        return serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress());
    }

    private static void login(ScriptedServerConnection server, SSLContext sslContext, Mode mode) throws IOException {
        if (mode != Mode.DIRECT_TLS) {
            server.establishTls(sslContext);
        }
        if (mode == Mode.STARTTLS_RESUMABLE) {
            server.login("resumable");
        } else {
            server.loginWithoutSm();
        }
    }

    private static void awaitFullQueue(XMPPTCPConnection connection) throws InterruptedException {
        final BlockingQueue<?> queue = Whitebox.getInternalState(connection.packetWriter, "queue", BlockingQueue.class);
        final long deadline = System.currentTimeMillis() + 30_000;
        int fullSince = 0;
        // The queue is also full for a moment while the writer still writes.
        while (fullSince < 10) {
            assertTrue(System.currentTimeMillis() < deadline, "The queue did not get full");
            fullSince = queue.remainingCapacity() == 0 ? fullSince + 1 : 0;
            Thread.sleep(50);
        }
    }

    private static String createBody() {
        char[] body = new char[20_000];
        Arrays.fill(body, 'x');
        return new String(body);
    }

    private static XMPPTCPConnection createConnection(ServerSocket serverSocket, Mode mode)
                    throws XmppStringprepException, GeneralSecurityException {
        XMPPTCPConnectionConfiguration.Builder builder = XMPPTCPConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.ifpossible)
                        .setHostnameVerifier((hostname, session) -> true)
                        .setSendPresence(false);
        TLSUtils.acceptAllCertificates(builder);
        if (mode == Mode.DIRECT_TLS) {
            builder.setSocketFactory(createClientSslContext().getSocketFactory());
        }
        XMPPTCPConnection connection = new XMPPTCPConnection(builder.build());
        connection.setUseStreamManagement(mode == Mode.STARTTLS_RESUMABLE);
        connection.setReplyTimeout(30_000);
        return connection;
    }
}
