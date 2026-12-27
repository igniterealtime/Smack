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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.NotConnectedException;
import org.jivesoftware.smack.SmackException.SecurityRequiredByClientException;
import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.sasl.core.SASLAnonymous;
import org.jivesoftware.smack.test.util.SmackTestSuite;
import org.jivesoftware.smack.util.TLSUtils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests that {@link SecurityMode#required} is honored by every connection of a {@link XMPPTCPConnection}, no matter how
 * its previous connection ended, using a scripted server on the loopback interface.
 */
@Timeout(120)
public class XMPPTCPConnectionSecurityModeTest extends SmackTestSuite {

    private static final HostnameVerifier ACCEPT_ALL = (hostname, sslSession) -> true;

    @Test
    public void tlsIsRequiredAfterConnectionIsLostWhileConnecting() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        tlsIsRequiredAfterFailedReconnect(sslContext, s -> {
            s.establishTls(sslContext);
            s.expectStreamOpen();
            s.close();
        }, connection -> {
            assertThrows(SmackException.class, () -> connection.connect());
            assertFalse(connection.isSecureConnection());
        });
    }

    @Test
    public void tlsIsRequiredAfterConnectionIsLostDuringLogin() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        tlsIsRequiredAfterFailedReconnect(sslContext, s -> {
            s.establishTls(sslContext);
            s.openStream(ScriptedServerConnection.MECHANISMS);
            s.expectAuth();
            s.close();
        }, connection -> {
            connection.connect();
            assertTrue(connection.isSecureConnection());
            // The login only fails after the reply timeout.
            connection.setReplyTimeout(1000);
            assertThrows(SmackException.class, () -> connection.login());
            connection.setReplyTimeout(30_000);
            // The connection is shut down by its reader thread, once the login failed.
            XMPPTCPConnectionReconnectTest.awaitDisconnected(connection);
            assertFalse(connection.isSecureConnection());
        });
    }

    @Test
    public void tlsIsRequiredAfterAuthenticationWasRejected() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        tlsIsRequiredAfterFailedReconnect(sslContext, s -> {
            s.establishTls(sslContext);
            s.rejectAuthentication();
        }, connection -> {
            connection.connect();
            assertTrue(connection.isSecureConnection());
            assertThrows(SASLErrorException.class, () -> connection.login());
            connection.disconnect();
            assertFalse(connection.isSecureConnection());
        });
    }

    /**
     * Even if there was no attempt to shut the previous connection down.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void tlsIsRequiredIfPreviousConnectionWasNotShutDown() throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        tlsIsRequiredAfterFailedReconnect(sslContext, s -> {
            s.establishTls(sslContext);
            s.openStream(ScriptedServerConnection.MECHANISMS);
        }, connection -> {
            connection.connect();
            assertTrue(connection.isSecureConnection());
        });
    }

    private interface ClientScript {
        void run(XMPPTCPConnection connection) throws Exception;
    }

    private static void tlsIsRequiredAfterFailedReconnect(SSLContext sslContext, ScriptedServerConnection.Script script,
                    ClientScript failingReconnect) throws Exception {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnection connection = new XMPPTCPConnection(
                            createConfiguration(serverSocket, SecurityMode.required, ACCEPT_ALL));
            connection.setReplyTimeout(30_000);
            try {
                // A connection which is lost, but whose stream can be resumed.
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.establishTls(sslContext);
                    s.login("resumable");
                });
                connection.connect();
                connection.login();
                connection.instantShutdown();
                server.get(30, TimeUnit.SECONDS).close();
                assertTrue(connection.isDisconnectedButSmResumptionPossible());
                assertFalse(connection.isSecureConnection());

                server = ScriptedServerConnection.accept(serverSocket, script);
                failingReconnect.run(connection);
                // Only close the connection once the test is done with the next one. This includes that it is not closed
                // by the garbage collector: if the client did not shut it down, then this would affect the next one.
                ScriptedServerConnection previousServerConnection = server.get(30, TimeUnit.SECONDS);

                // The server does not offer STARTTLS any more.
                server = ScriptedServerConnection.accept(serverSocket,
                                s -> s.openStream(ScriptedServerConnection.MECHANISMS));
                assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
                assertFalse(connection.isSecureConnection());
                assertFalse(connection.isConnected());
                server.get(30, TimeUnit.SECONDS).close();
                previousServerConnection.close();
            } finally {
                connection.instantShutdown();
            }
        }
    }

    @Test
    public void tlsIsRequiredIfPreviousConnectionEstablishesTlsLate() throws Exception {
        previousConnectionEstablishesTlsLate(SecurityMode.required, s -> { }, connection -> {
            assertThrows(SecurityRequiredByClientException.class, () -> connection.connect());
            assertFalse(connection.isSecureConnection());
        });
    }

    /**
     * If TLS is not required, then the SASL mechanism must not be provided with the TLS session of another connection.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void saslMechanismIsNotProvidedWithTlsSessionOfPreviousConnection() throws Exception {
        final List<Optional<SSLSession>> sslSessions = new CopyOnWriteArrayList<>();
        SASLAuthentication.registerSASLMechanism(new SslSessionRecordingMechanism(sslSessions));
        try {
            previousConnectionEstablishesTlsLate(SecurityMode.ifpossible, s -> {
                s.expectAuth();
                s.send(ScriptedServerConnection.SASL_FAILURE);
            }, connection -> {
                connection.connect();
                assertFalse(connection.isSecureConnection());
                assertThrows(SASLErrorException.class, () -> connection.login());
            });
        } finally {
            SASLAuthentication.unregisterSASLMechanism(SslSessionRecordingMechanism.class.getName());
        }
        assertEquals(Collections.singletonList(Optional.empty()), sslSessions);
    }

    private static final class SslSessionRecordingMechanism extends SASLAnonymous {
        private final List<Optional<SSLSession>> sslSessions;

        private SslSessionRecordingMechanism(List<Optional<SSLSession>> sslSessions) {
            this.sslSessions = sslSessions;
        }

        @Override
        public int getPriority() {
            return 1;
        }

        @Override
        protected byte[] getAuthenticationText() {
            sslSessions.add(Optional.ofNullable(sslSession));
            return super.getAuthenticationText();
        }

        @Override
        public SASLAnonymous newInstance() {
            return new SslSessionRecordingMechanism(sslSessions);
        }
    }

    /**
     * The reader thread of a previous connection may still be busy with the establishment of TLS once the next connection
     * is established, for example because a hostname verifier asks the user. This must not affect the next connection.
     *
     * @param securityMode the security mode of the client.
     * @param serverScript what the server does after it opened the stream of the next connection, without offering TLS.
     * @param clientScript what the client does after it gave up on the previous connection.
     * @throws Exception if an exception occurs.
     */
    private static void previousConnectionEstablishesTlsLate(SecurityMode securityMode,
                    ScriptedServerConnection.Script serverScript, ClientScript clientScript) throws Exception {
        final SSLContext sslContext = XmppTcpTransportModuleTest.createServerSslContext();
        final CompletableFuture<Thread> verifying = new CompletableFuture<>();
        final CountDownLatch verified = new CountDownLatch(1);
        final CountDownLatch tlsEstablished = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            XMPPTCPConnectionConfiguration configuration = createConfiguration(serverSocket, securityMode, (hostname, sslSession) -> {
                verifying.complete(Thread.currentThread());
                awaitLatch(verified);
                return true;
            });
            XMPPTCPConnection connection = new XMPPTCPConnection(configuration) {
                @Override
                protected void sendInternal(TopLevelStreamElement element) throws NotConnectedException, InterruptedException {
                    if (Thread.currentThread().equals(verifying.getNow(null))) {
                        // The first thing the reader thread does after TLS was established is to open a new stream.
                        tlsEstablished.countDown();
                        awaitLatch(finish);
                    }
                    super.sendInternal(element);
                }
            };
            connection.setReplyTimeout(30_000);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                                s -> s.establishTls(sslContext));
                FutureTask<Void> firstConnect = new FutureTask<>(() -> {
                    connection.connect();
                    return null;
                });
                Thread firstConnectThread = new Thread(firstConnect, "First connect()");
                firstConnectThread.start();
                verifying.get(30, TimeUnit.SECONDS);
                server.get(30, TimeUnit.SECONDS).close();
                // Give up on the first connection. Do not wait long for its reader thread to terminate, as it does not.
                connection.setReplyTimeout(100);
                firstConnectThread.interrupt();
                ExecutionException exception = assertThrows(ExecutionException.class,
                                () -> firstConnect.get(30, TimeUnit.SECONDS));
                assertInstanceOf(InterruptedException.class, exception.getCause());
                connection.setReplyTimeout(30_000);

                server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.expectStreamOpen();
                    verified.countDown();
                    awaitLatch(tlsEstablished);
                    // No STARTTLS.
                    s.sendStreamOpen(ScriptedServerConnection.MECHANISMS);
                    serverScript.run(s);
                });
                clientScript.run(connection);
                server.get(30, TimeUnit.SECONDS).close();
            } finally {
                verified.countDown();
                finish.countDown();
                connection.instantShutdown();
            }
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(60, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static XMPPTCPConnectionConfiguration createConfiguration(ServerSocket serverSocket,
                    SecurityMode securityMode, HostnameVerifier hostnameVerifier) throws Exception {
        XMPPTCPConnectionConfiguration.Builder builder = XMPPTCPConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(securityMode)
                        .setHostnameVerifier(hostnameVerifier)
                        .setSendPresence(false);
        TLSUtils.acceptAllCertificates(builder);
        return builder.build();
    }
}
