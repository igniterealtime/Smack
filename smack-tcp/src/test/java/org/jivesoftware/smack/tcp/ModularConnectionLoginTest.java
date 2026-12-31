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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.SASLAuthentication;
import org.jivesoftware.smack.SmackException;
import org.jivesoftware.smack.SmackException.SmackSaslException;
import org.jivesoftware.smack.XMPPConnection;
import org.jivesoftware.smack.XMPPException;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.fast.FastModule;
import org.jivesoftware.smack.fast.FastModuleDescriptor;
import org.jivesoftware.smack.fast.FastToken;
import org.jivesoftware.smack.sasl.SASLErrorException;
import org.jivesoftware.smack.sasl.core.SASLAnonymous;
import org.jivesoftware.smack.sasl.sasl2.Sasl2ModuleDescriptor;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jxmpp.stringprep.XmppStringprepException;

/**
 * Tests for the login with a {@link ModularXmppClientToServerConnection}.
 */
@Timeout(120)
public class ModularConnectionLoginTest extends SmackTestSuite {

    private static final String STARTTLS = "<starttls xmlns='urn:ietf:params:xml:ns:xmpp-tls'/>";

    private static final String BOUND = "<bound xmlns='urn:xmpp:bind:0'/>";

    private static final String BIND2 = "<bind xmlns='urn:xmpp:bind:0'/>";

    private static final String FAST_MECHANISM = "HT-SHA-256-NONE";

    private static final String EMPTY_FEATURES = "<stream:features/>";

    /**
     * When the SASL mechanism throws.
     */
    private enum ThrowOn {
        INITIAL_RESPONSE,
        CHALLENGE,
        SUCCESS,
    }

    /**
     * A SASL mechanism which is preferred over the regular one, but which always throws.
     */
    private static final class ThrowingAnonymous extends SASLAnonymous {
        private final ThrowOn throwOn;

        private ThrowingAnonymous(ThrowOn throwOn) {
            this.throwOn = throwOn;
        }

        @Override
        public int getPriority() {
            return 1;
        }

        @Override
        protected byte[] getAuthenticationText() {
            if (throwOn != ThrowOn.INITIAL_RESPONSE) {
                return super.getAuthenticationText();
            }
            throw new IllegalStateException("Deliberately thrown by test");
        }

        @Override
        protected byte[] evaluateChallenge(byte[] challenge) {
            throw new IllegalStateException("Deliberately thrown by test");
        }

        @Override
        public void checkIfSuccessfulOrThrow() {
            throw new IllegalStateException("Deliberately thrown by test");
        }

        @Override
        public ThrowingAnonymous newInstance() {
            return new ThrowingAnonymous(throwOn);
        }
    }

    /**
     * An SSL context that fails to create the engine, which is done before the TLS handshake.
     */
    private static final class ThrowingSslContext extends SSLContext {
        private ThrowingSslContext() {
            super(new SSLContextSpi() {
                @Override
                protected void engineInit(KeyManager[] keyManagers, TrustManager[] trustManagers,
                                SecureRandom secureRandom) {
                }

                @Override
                protected SSLSocketFactory engineGetSocketFactory() {
                    throw new UnsupportedOperationException();
                }

                @Override
                protected SSLServerSocketFactory engineGetServerSocketFactory() {
                    throw new UnsupportedOperationException();
                }

                @Override
                protected SSLEngine engineCreateSSLEngine() {
                    throw new IllegalStateException("Deliberately thrown by test");
                }

                @Override
                protected SSLEngine engineCreateSSLEngine(String host, int port) {
                    return engineCreateSSLEngine();
                }

                @Override
                protected SSLSessionContext engineGetServerSessionContext() {
                    return null;
                }

                @Override
                protected SSLSessionContext engineGetClientSessionContext() {
                    return null;
                }
            }, null, "TLS");
        }
    }

    /**
     * A login that failed because of an unchecked exception must not leave the connection in a state between
     * connected and authenticated, from which it is not possible to log in.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @Test
    public void loginIsPossibleAfterRuntimeException() throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                            s -> s.authenticateWithSasl2(BIND2, BOUND, EMPTY_FEATURES));
            try {
                connection.connect();

                assertLoginThrows(connection, new ThrowingAnonymous(ThrowOn.INITIAL_RESPONSE));
                assertTrue(connection.isConnected());
                assertFalse(connection.isAuthenticated());

                connection.login();
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If an unchecked exception is thrown while a challenge is processed, then the authentication is still in progress for
     * the server. And if it is thrown after the server reported success, then the server considers the stream as
     * authenticated. In both cases it can not be used for another login, hence the connection has to be shut down.
     *
     * @param throwOn when the exception is thrown.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @EnumSource(value = ThrowOn.class, names = { "CHALLENGE", "SUCCESS" })
    public void connectionIsShutDownAfterRuntimeExceptionOnceAuthenticationStarted(ThrowOn throwOn) throws IOException,
                    SmackException, XMPPException, InterruptedException, ExecutionException, TimeoutException {
        testConnectionIsShutDownAfterFailedLogin(s -> {
            if (throwOn == ThrowOn.CHALLENGE) {
                s.openStreamWithSasl2(BIND2);
                s.expect("</authenticate>");
                s.send("<challenge xmlns='urn:xmpp:sasl:2'/>");
            } else {
                s.authenticateWithSasl2(BIND2, BOUND, EMPTY_FEATURES);
            }
        }, connection -> assertLoginThrows(connection, new ThrowingAnonymous(throwOn)));
    }

    /**
     * If the client gives up while the authentication is in progress, then the server must disconnect the client if it
     * tries to authenticate again (XEP-0388 § 2.4). Hence the connection has to be shut down.
     *
     * @param response what the server sends in response to the authentication request.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "<challenge xmlns='urn:xmpp:sasl:2'>not valid Base64!</challenge>",
        "<continue xmlns='urn:xmpp:sasl:2'><tasks><task>TOTP-EXAMPLE</task></tasks></continue>",
    })
    public void connectionIsShutDownIfAuthenticationIsNotCompleted(String response) throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        testConnectionIsShutDownAfterFailedLogin(s -> {
            s.openStreamWithSasl2(BIND2);
            s.expect("</authenticate>");
            s.send(response);
        }, connection -> assertThrows(SmackSaslException.class, () -> connection.login()));
    }

    /**
     * If the server closes its stream while the authentication is in progress, then the connection must be disconnected
     * orderly, which includes that the connection listeners are notified.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time, or if the listener was not notified.
     */
    @Test
    public void listenerIsNotifiedIfServerClosesStreamWhileAuthenticating() throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            CompletableFuture<Void> connectionClosed = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosed() {
                    connectionClosed.complete(null);
                }
            });
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.openStreamWithSasl2(BIND2);
                s.expect("</authenticate>");
                s.send("</stream:stream>");
                s.expect("</stream:stream>");
            });
            try {
                connection.connect();
                // The login does not fail before the reply timeout.
                connection.setReplyTimeout(1000);
                assertThrows(SmackException.class, () -> connection.login());
                connectionClosed.get(30, TimeUnit.SECONDS);
                assertFalse(connection.isConnected());
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static void testConnectionIsShutDownAfterFailedLogin(ScriptedServerConnection.Script script,
                    Consumer<ModularXmppClientToServerConnection> failingLogin) throws IOException, SmackException,
                    XMPPException, InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                script.run(s);
                s.readUntilClosed();
            });
            try {
                connection.connect();
                failingLogin.accept(connection);
                assertFalse(connection.isConnected());
                server.get(30, TimeUnit.SECONDS);

                server = ScriptedServerConnection.accept(serverSocket,
                                s -> s.authenticateWithSasl2(BIND2, BOUND, EMPTY_FEATURES));
                connection.connect().login();
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * If the server rejects the authentication, then the state of the stream is unchanged (XEP-0388 § 2.6), and it can be
     * used for another login.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @Test
    public void loginIsPossibleAfterRejectedAuthentication() throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                s.openStreamWithSasl2(BIND2);
                s.expect("</authenticate>");
                s.send("<failure xmlns='urn:xmpp:sasl:2'>"
                                + "<not-authorized xmlns='urn:ietf:params:xml:ns:xmpp-sasl'/></failure>");
                s.acceptSasl2Authentication(BOUND, EMPTY_FEATURES);
            });
            try {
                connection.connect();
                assertThrows(SASLErrorException.class, () -> connection.login());
                assertTrue(connection.isConnected());

                connection.login();
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static void assertLoginThrows(ModularXmppClientToServerConnection connection, ThrowingAnonymous mechanism) {
        SASLAuthentication.registerSASLMechanism(mechanism);
        try {
            assertThrows(IllegalStateException.class, () -> connection.login());
        } finally {
            SASLAuthentication.unregisterSASLMechanism(ThrowingAnonymous.class.getName());
        }
    }

    /**
     * An unchecked exception while the connection is established must leave a connection that is disconnected, and that
     * can be connected again.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @Test
    public void connectIsPossibleAfterRuntimeException() throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnectionConfiguration.Builder builder = configurationBuilder(serverSocket)
                            .setSecurityMode(SecurityMode.ifpossible)
                            .setSslContextFactory(ThrowingSslContext::new);
            ModularXmppClientToServerConnection connection = createConnection(builder);
            try {
                FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                    s.openStream(STARTTLS);
                    s.expect("<starttls");
                    s.expect(">");
                    s.send("<proceed xmlns='urn:ietf:params:xml:ns:xmpp-tls'/>");
                    s.readUntilClosed();
                });
                assertThrows(IllegalStateException.class, () -> connection.connect());
                assertFalse(connection.isConnected());
                server.get(30, TimeUnit.SECONDS);

                server = ScriptedServerConnection.accept(serverSocket,
                                s -> s.authenticateWithSasl2(BIND2, BOUND, EMPTY_FEATURES));
                connection.connect().login();
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The used SASL mechanism is already known when the connection listeners are notified.
     *
     * @param sasl2 if SASL2 (XEP-0388) is used.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void usedSaslMechanismIsReported(boolean sasl2) throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket, s -> {
                if (sasl2) {
                    s.authenticateWithSasl2(BIND2, BOUND, EMPTY_FEATURES);
                } else {
                    s.authenticate("<bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'/>");
                    s.bind();
                }
            });
            CompletableFuture<Boolean> anonymousInListener = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void authenticated(XMPPConnection authenticatedConnection, boolean resumed) {
                    anonymousInListener.complete(authenticatedConnection.isAnonymous());
                }
            });
            try {
                connection.connect();
                assertNull(connection.getUsedSaslMechansism());

                connection.login();
                assertEquals("ANONYMOUS", connection.getUsedSaslMechansism());
                assertTrue(connection.isAnonymous());
                assertTrue(anonymousInListener.get(30, TimeUnit.SECONDS));
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
            assertFalse(connection.isAnonymous());
            assertEquals("ANONYMOUS", connection.getUsedSaslMechansism());
        }
    }

    /**
     * The connection was never authenticated, hence no mechanism must be reported.
     *
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @Test
    public void noUsedSaslMechanismIsReportedAfterFailedLogin() throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(serverSocket);
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                            ScriptedServerConnection::rejectAuthentication);
            try {
                connection.connect();
                assertThrows(SASLErrorException.class, () -> connection.login());
                assertNull(connection.getUsedSaslMechansism());
                connection.disconnect();
                server.get(30, TimeUnit.SECONDS);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    /**
     * The mechanisms used by FAST require the username. If there is none, then a stored token must not be used, and no token
     * must be requested, as the next login would fail with it.
     *
     * @param tokenStored if there is already a token.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void fastIsNotUsedWithoutUsername(boolean tokenStored) throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        testFastIsNotUsed(ModularXmppClientToServerConnectionConfiguration.builder().allowEmptyOrNullUsernames(),
                        tokenStored);
    }

    /**
     * Clients that use FAST must provide a user-agent with an id (XEP-0484 § 4.1).
     *
     * @param tokenStored if there is already a token.
     * @throws IOException if an I/O error occurs.
     * @throws SmackException if Smack detected an exceptional situation.
     * @throws XMPPException if an XMPP protocol error was received.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws ExecutionException if the scripted server failed.
     * @throws TimeoutException if the scripted server did not finish in time.
     */
    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void fastIsNotUsedWithoutUserAgentId(boolean tokenStored) throws IOException, SmackException, XMPPException,
                    InterruptedException, ExecutionException, TimeoutException {
        testFastIsNotUsed(ModularXmppClientToServerConnectionConfiguration.builder()
                        .setUsernameAndPassword("alice", "secret")
                        .with(Sasl2ModuleDescriptor.Builder.class)
                        .setUserAgent((UUID) null, "Test", null)
                        .buildModule(), tokenStored);
    }

    private static void testFastIsNotUsed(ModularXmppClientToServerConnectionConfiguration.Builder builder,
                    boolean tokenStored) throws IOException, SmackException, XMPPException, InterruptedException,
                    ExecutionException, TimeoutException {
        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ModularXmppClientToServerConnection connection = createConnection(
                            builder
                                            .setXmppDomain("example.org")
                                            .addEnabledSaslMechanism(Arrays.asList("ANONYMOUS", FAST_MECHANISM))
                                            .setHostAddress(serverSocket.getInetAddress())
                                            .setPort(serverSocket.getLocalPort())
                                            .setSecurityMode(SecurityMode.disabled)
                                            .setSendPresence(false));
            if (tokenStored) {
                FastModule fastModule = connection.getConnectionModuleFor(FastModuleDescriptor.class);
                fastModule.setFastToken(new FastToken("token", FAST_MECHANISM));
            }
            CompletableFuture<String> authenticate = new CompletableFuture<>();
            FutureTask<ScriptedServerConnection> server = ScriptedServerConnection.accept(serverSocket,
                            s -> authenticate.complete(s.authenticateWithSasl2(
                                            BIND2 + "<fast xmlns='urn:xmpp:fast:0'><mechanism>" + FAST_MECHANISM
                                                            + "</mechanism></fast>",
                                            BOUND, EMPTY_FEATURES)));
            try {
                connection.connect().login();
                assertTrue(connection.isAuthenticated());
                server.get(30, TimeUnit.SECONDS);

                String authenticateElement = authenticate.get(30, TimeUnit.SECONDS);
                assertTrue(authenticateElement.contains("mechanism='ANONYMOUS'"), authenticateElement);
                assertFalse(authenticateElement.contains("urn:xmpp:fast:0"), authenticateElement);
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static ModularXmppClientToServerConnectionConfiguration.Builder configurationBuilder(
                    ServerSocket serverSocket) throws XmppStringprepException {
        return ModularXmppClientToServerConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false);
    }

    private static ModularXmppClientToServerConnection createConnection(ServerSocket serverSocket)
                    throws XmppStringprepException {
        return createConnection(configurationBuilder(serverSocket));
    }

    private static ModularXmppClientToServerConnection createConnection(
                    ModularXmppClientToServerConnectionConfiguration.Builder builder) {
        ModularXmppClientToServerConnection connection = new ModularXmppClientToServerConnection(builder.build());
        connection.setReplyTimeout(30_000);
        return connection;
    }
}
