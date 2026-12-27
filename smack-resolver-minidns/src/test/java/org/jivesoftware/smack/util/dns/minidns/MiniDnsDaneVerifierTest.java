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
package org.jivesoftware.smack.util.dns.minidns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.minidns.dane.DaneVerificationResult;
import org.minidns.dane.DaneVerifier;

/**
 * Tests which certificates are accepted during the TLS handshake. The certificate of the server is self-signed, hence PKIX
 * validation using the default trust manager always fails.
 */
@Timeout(120)
public class MiniDnsDaneVerifierTest {

    private static final Logger LOGGER = Logger.getLogger(MiniDnsDaneVerifierTest.class.getName());

    private static final String HOSTNAME = "example.org";

    /**
     * The port the client believes to be connected to if {@link Transport#engine} is used.
     */
    private static final int ENGINE_PORT = 5222;

    /**
     * How TLS is performed. The trust manager is invoked via different methods.
     */
    private enum Transport {
        /**
         * Like XMPPTCPConnection.
         */
        socket {
            @Override
            SSLSession handshake(SSLContext sslContext) throws IOException {
                Socket plain = new Socket(serverSocket.getInetAddress(), serverSocket.getLocalPort());
                try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory().createSocket(plain, HOSTNAME, plain.getPort(), true)) {
                    socket.setEnabledProtocols(PROTOCOLS);
                    socket.setSoTimeout(30_000);
                    socket.startHandshake();
                    return socket.getSession();
                }
            }

            @Override
            int getPort() {
                return serverSocket.getLocalPort();
            }
        },
        /**
         * Like ModularXmppClientToServerConnection, and the WebSocket implementation of Java. Client and server exchange the
         * TLS records directly.
         */
        engine {
            @Override
            SSLSession handshake(SSLContext sslContext) throws IOException {
                SSLEngine client = sslContext.createSSLEngine(HOSTNAME, ENGINE_PORT);
                client.setUseClientMode(true);
                client.setEnabledProtocols(PROTOCOLS);
                SSLEngine server = serverSslContext.createSSLEngine();
                server.setUseClientMode(false);
                final int bufferSize = 4 * client.getSession().getPacketBufferSize();
                ByteBuffer clientToServer = ByteBuffer.allocate(bufferSize);
                ByteBuffer serverToClient = ByteBuffer.allocate(bufferSize);
                for (int i = 0; i < 1000; i++) {
                    boolean clientFinished = step(client, serverToClient, clientToServer);
                    boolean serverFinished = step(server, clientToServer, serverToClient);
                    if (clientFinished && serverFinished) {
                        return client.getSession();
                    }
                }
                throw new IOException("The handshake did not finish");
            }

            @Override
            int getPort() {
                return ENGINE_PORT;
            }
        },
        ;

        /**
         * Perform a TLS handshake, using TLS 1.2, as with TLS 1.3 a session can only be resumed after the client received
         * a ticket.
         *
         * @param sslContext the SSL context of the client.
         * @return the TLS session.
         * @throws IOException if the handshake failed.
         */
        abstract SSLSession handshake(SSLContext sslContext) throws IOException;

        abstract int getPort();
    }

    private static final String[] PROTOCOLS = { "TLSv1.2" };

    /**
     * Perform the next step of the handshake.
     *
     * @return true if there is nothing left to do for this engine.
     */
    private static boolean step(SSLEngine engine, ByteBuffer incoming, ByteBuffer outgoing) throws SSLException {
        switch (engine.getHandshakeStatus()) {
        case NEED_TASK:
            Runnable task;
            while ((task = engine.getDelegatedTask()) != null) {
                task.run();
            }
            return false;
        case NEED_WRAP:
            engine.wrap(ByteBuffer.allocate(0), outgoing);
            return false;
        case NEED_UNWRAP:
            incoming.flip();
            engine.unwrap(incoming, ByteBuffer.allocate(engine.getSession().getApplicationBufferSize()));
            incoming.compact();
            return false;
        default:
            // Before the first step the handshake has to be started, afterwards it is finished.
            if (engine.getSession().getProtocol().equals("NONE")) {
                engine.beginHandshake();
                return false;
            }
            return true;
        }
    }

    private static SSLContext serverSslContext;

    private static ServerSocket serverSocket;

    /**
     * Performs TLS handshakes until its socket is closed.
     */
    private static Thread server;

    @BeforeAll
    public static void startServer() throws Exception {
        serverSslContext = createServerSslContext();
        serverSocket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        server = new Thread(() -> {
            while (!serverSocket.isClosed()) {
                try (Socket plain = serverSocket.accept();
                     SSLSocket socket = (SSLSocket) serverSslContext.getSocketFactory().createSocket(plain, null, true)) {
                    socket.startHandshake();
                    // Wait for the client to close the connection.
                    while (socket.getInputStream().read() != -1) {
                        LOGGER.fine("Ignoring data of the client");
                    }
                } catch (IOException e) {
                    // Expected if the client rejects the certificate.
                }
            }
        }, "TLS server");
        server.setDaemon(true);
        server.start();
    }

    @AfterAll
    public static void stopServer() throws Exception {
        if (serverSocket == null) {
            return;
        }
        serverSocket.close();
        server.join(10_000);
    }

    @ParameterizedTest
    @EnumSource(Transport.class)
    public void certificateVerifiedByDaneIsAccepted(Transport transport) throws Exception {
        TestDaneVerifier daneVerifier = new TestDaneVerifier(DaneVerificationResult.verified);
        SSLContext sslContext = createClientSslContext(daneVerifier, null);
        // The certificate is only verified once, as the second handshake resumes the TLS session.
        for (int i = 0; i < 2; i++) {
            handshake(transport, daneVerifier, sslContext);
            assertEquals(Collections.singletonList(HOSTNAME + ':' + transport.getPort()), daneVerifier.queries);
        }
    }

    /**
     * Unless DANE verification is the only requirement, PKIX validation is required. Verify that a certificate which fails
     * it is rejected during the handshake, and that this is also the case for further handshakes. TLS sessions of a rejected
     * certificate must not be resumed, as a resumed session does not verify the certificate again.
     *
     * @param result the result of the DANE verification.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(value = DaneVerificationResult.class, mode = EnumSource.Mode.EXCLUDE, names = "verified")
    public void untrustedCertificateIsRejected(DaneVerificationResult result) throws Exception {
        for (Transport transport : Transport.values()) {
            TestDaneVerifier daneVerifier = new TestDaneVerifier(result);
            SSLContext sslContext = createClientSslContext(daneVerifier, null);
            for (int i = 1; i <= 3; i++) {
                assertThrows(SSLHandshakeException.class, () -> transport.handshake(sslContext));
                assertEquals(i, daneVerifier.queries.size());
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = DaneVerificationResult.class, mode = EnumSource.Mode.EXCLUDE, names = "verified")
    public void customTrustManagerIsUsed(DaneVerificationResult result) throws Exception {
        for (Transport transport : Transport.values()) {
            TestDaneVerifier daneVerifier = new TestDaneVerifier(result);
            AcceptAllTrustManager trustManager = new AcceptAllTrustManager();
            handshake(transport, daneVerifier, createClientSslContext(daneVerifier, trustManager));
            assertEquals(1, trustManager.invocations.size());
        }
    }

    /**
     * A certificate which does not match the TLSA RRs, or for which it is not known if it does because the TLSA RRs could
     * not be queried, must be rejected, even if it is trusted otherwise.
     *
     * @param ioException if the TLSA RRs could not be queried.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void certificateIsRejectedIfDaneFails(boolean ioException) throws Exception {
        for (Transport transport : Transport.values()) {
            TestDaneVerifier daneVerifier = createFailingDaneVerifier(ioException);
            AcceptAllTrustManager trustManager = new AcceptAllTrustManager();
            SSLContext sslContext = createClientSslContext(daneVerifier, trustManager);
            for (int i = 1; i <= 2; i++) {
                assertThrows(SSLHandshakeException.class, () -> transport.handshake(sslContext));
                assertEquals(i, daneVerifier.queries.size());
            }
            assertEquals(Collections.emptyList(), trustManager.invocations);
        }
    }

    /**
     * An SSLContext may be used by multiple configurations. If it was initialized again, then the trust manager which
     * performs DANE verification is not asked during the handshake.
     *
     * @param transport how TLS is performed.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(Transport.class)
    public void certificateIsVerifiedIfTrustManagerWasReplaced(Transport transport) throws Exception {
        for (boolean ioException : new boolean[] { true, false }) {
            TestDaneVerifier daneVerifier = createFailingDaneVerifier(ioException);
            SSLContext sslContext = createClientSslContext(daneVerifier, new AcceptAllTrustManager());
            sslContext.init(null, new TrustManager[] { new AcceptAllTrustManager() }, null);
            assertRejectedAfterHandshake(transport, daneVerifier, sslContext);
        }
        for (DaneVerificationResult result : DaneVerificationResult.values()) {
            TestDaneVerifier daneVerifier = new TestDaneVerifier(result);
            SSLContext sslContext = createClientSslContext(daneVerifier, null);
            sslContext.init(null, new TrustManager[] { new AcceptAllTrustManager() }, null);
            if (result == DaneVerificationResult.verified) {
                handshake(transport, daneVerifier, sslContext);
            } else {
                assertRejectedAfterHandshake(transport, daneVerifier, sslContext);
            }
            assertEquals(Collections.singletonList(HOSTNAME + ':' + transport.getPort()), daneVerifier.queries);
        }
    }

    /**
     * A TLS session may have been established before the SSLContext was initialized to perform DANE verification. No trust
     * manager is asked if this session is resumed.
     *
     * @param transport how TLS is performed.
     * @throws Exception if an exception occurs.
     */
    @ParameterizedTest
    @EnumSource(Transport.class)
    public void certificateOfPreviousSessionIsVerified(Transport transport) throws Exception {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[] { new AcceptAllTrustManager() }, null);
        transport.handshake(sslContext);

        TestDaneVerifier daneVerifier = createFailingDaneVerifier(false);
        AcceptAllTrustManager trustManager = new AcceptAllTrustManager();
        initialize(sslContext, daneVerifier, trustManager);
        assertRejectedAfterHandshake(transport, daneVerifier, sslContext);
        assertEquals(Collections.emptyList(), trustManager.invocations);
    }

    @ParameterizedTest
    @EnumSource(Transport.class)
    public void sslContextCanBeShared(Transport transport) throws Exception {
        TestDaneVerifier first = new TestDaneVerifier(DaneVerificationResult.verified);
        SSLContext sslContext = createClientSslContext(first, null);
        TestDaneVerifier second = new TestDaneVerifier(DaneVerificationResult.verified);
        initialize(sslContext, second, null);
        handshake(transport, first, sslContext);
        handshake(transport, second, sslContext);
    }

    @Test
    public void verifierCanOnlyBeInitializedOnce() throws Exception {
        MiniDnsDaneVerifier verifier = new MiniDnsDaneVerifier(new TestDaneVerifier(DaneVerificationResult.verified));
        verifier.init(SSLContext.getInstance("TLS"), null, null, null);
        assertThrows(IllegalStateException.class, () -> verifier.init(SSLContext.getInstance("TLS"), null, null, null));
    }

    private static TestDaneVerifier createFailingDaneVerifier(boolean ioException) {
        return new TestDaneVerifier(ioException ? new IOException("no response") : new CertificateException("mismatch"));
    }

    private static SSLContext createClientSslContext(TestDaneVerifier daneVerifier, X509TrustManager trustManager)
                    throws Exception {
        SSLContext sslContext = SSLContext.getInstance("TLS");
        initialize(sslContext, daneVerifier, trustManager);
        return sslContext;
    }

    private static void initialize(SSLContext sslContext, TestDaneVerifier daneVerifier, X509TrustManager trustManager)
                    throws Exception {
        daneVerifier.smackDaneVerifier = new MiniDnsDaneVerifier(daneVerifier);
        daneVerifier.smackDaneVerifier.init(sslContext, null, trustManager, null);
    }

    private static void handshake(Transport transport, TestDaneVerifier daneVerifier, SSLContext sslContext)
                    throws Exception {
        SSLSession sslSession = transport.handshake(sslContext);
        daneVerifier.smackDaneVerifier.finish(sslSession);
    }

    private static void assertRejectedAfterHandshake(Transport transport, TestDaneVerifier daneVerifier,
                    SSLContext sslContext) throws Exception {
        SSLSession sslSession = transport.handshake(sslContext);
        assertThrows(CertificateException.class, () -> daneVerifier.smackDaneVerifier.finish(sslSession));
    }

    private static final class TestDaneVerifier extends DaneVerifier {

        private final List<String> queries = new CopyOnWriteArrayList<>();

        private final DaneVerificationResult result;

        private final Exception exception;

        private MiniDnsDaneVerifier smackDaneVerifier;

        private TestDaneVerifier(DaneVerificationResult result) {
            this.result = result;
            this.exception = null;
        }

        private TestDaneVerifier(Exception exception) {
            this.result = null;
            this.exception = exception;
        }

        @Override
        public DaneVerificationResult daneVerify(X509Certificate[] chain, String hostName, int port)
                        throws CertificateException, IOException {
            queries.add(hostName + ':' + port);
            if (exception instanceof IOException) {
                throw (IOException) exception;
            }
            if (exception instanceof CertificateException) {
                throw (CertificateException) exception;
            }
            return result;
        }
    }

    private static final class AcceptAllTrustManager implements X509TrustManager {

        private final List<X509Certificate> invocations = new CopyOnWriteArrayList<>();

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            invocations.add(chain[0]);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * Create the SSL context of the server, with a self-signed certificate which is created by the keytool of the JDK that
     * runs the test. The test is skipped if there is no keytool.
     *
     * @return the SSL context.
     * @throws Exception if an exception occurs.
     */
    private static SSLContext createServerSslContext() throws Exception {
        final Path keytool = Paths.get(System.getProperty("java.home"), "bin", "keytool");
        assumeTrue(Files.isExecutable(keytool), "The keytool of the JDK is required to create a certificate");

        final String password = "password";
        final Path directory = Files.createTempDirectory("smack-resolver-minidns-test");
        final Path keyStoreFile = directory.resolve("keystore.p12");
        try {
            Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "server", "-keyalg", "EC",
                            "-dname", "CN=" + HOSTNAME, "-validity", "2", "-storetype", "PKCS12", "-keystore",
                            keyStoreFile.toString(), "-storepass", password, "-keypass", password)
                            .redirectErrorStream(true)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .start();
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "keytool did not terminate");
            assertEquals(0, process.exitValue(), "keytool failed");

            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream inputStream = Files.newInputStream(keyStoreFile)) {
                keyStore.load(inputStream, password.toCharArray());
            }
            KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(keyStore, password.toCharArray());
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
            return sslContext;
        } finally {
            Files.deleteIfExists(keyStoreFile);
            Files.deleteIfExists(directory);
        }
    }
}
