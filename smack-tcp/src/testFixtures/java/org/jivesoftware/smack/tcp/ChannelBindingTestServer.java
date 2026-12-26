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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.AbstractXMPPConnection;
import org.jivesoftware.smack.ConnectionConfiguration;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.sasl.sasl2.Sasl2ModuleDescriptor;
import org.jivesoftware.smack.util.ByteUtils;
import org.jivesoftware.smack.util.TLSUtils;
import org.jivesoftware.smack.util.stringencoder.Base64;

/**
 * A server for tests of SASL channel binding. It requires STARTTLS, authenticates clients via SCRAM-SHA-256 and
 * SCRAM-SHA-256-PLUS, and binds a resource. Like a real server, it verifies the channel binding data, and it lets the
 * authentication fail if the client claims that the server does not support channel binding although it does.
 */
public final class ChannelBindingTestServer implements AutoCloseable {

    public static final String USERNAME = "alice";
    public static final String PASSWORD = "secret";

    private static final String SASL_NAMESPACE = "urn:ietf:params:xml:ns:xmpp-sasl";
    private static final String SASL2_NAMESPACE = "urn:xmpp:sasl:2";
    private static final String TLS_NAMESPACE = "urn:ietf:params:xml:ns:xmpp-tls";
    private static final String BIND_NAMESPACE = "urn:ietf:params:xml:ns:xmpp-bind";

    private static final String STREAM_OPEN = "<stream:stream xmlns='jabber:client'"
                    + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>";

    /**
     * The kind of the connection of the client.
     */
    public enum ClientKind {
        LEGACY,
        MODULAR_SASL,
        MODULAR_SASL2,
    }

    /**
     * Computes the channel binding data on the side of the server.
     */
    public interface ChannelBindingDataProvider {
        byte[] getChannelBindingData(SSLSocket sslSocket) throws Exception;
    }

    private final SSLContext sslContext;
    private final ServerSocket serverSocket;
    private final ChannelBindingDataProvider tlsServerEndPoint;
    private final ChannelBindingDataProvider tlsExporter;

    private volatile List<String> mechanisms = Arrays.asList("SCRAM-SHA-256-PLUS", "SCRAM-SHA-256", "PLAIN");
    private volatile List<String> channelBindingTypes = Collections.emptyList();

    private volatile boolean expectSasl2;

    /**
     * The mechanism and the GS2 header of every authentication attempt.
     */
    private final List<String> attempts = Collections.synchronizedList(new ArrayList<>());

    private final List<Exception> failures = Collections.synchronizedList(new ArrayList<>());

    /**
     * Create a new server.
     *
     * @param sslContext the SSL context of the server.
     * @param tlsServerEndPoint provides the data for 'tls-server-end-point'.
     * @param tlsExporter provides the data for 'tls-exporter'.
     * @throws IOException if an I/O error occurs.
     */
    public ChannelBindingTestServer(SSLContext sslContext, ChannelBindingDataProvider tlsServerEndPoint,
                    ChannelBindingDataProvider tlsExporter) throws IOException {
        this.sslContext = sslContext;
        this.tlsServerEndPoint = tlsServerEndPoint;
        this.tlsExporter = tlsExporter;
        this.serverSocket = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        startThread(() -> {
            while (true) {
                Socket socket;
                try {
                    socket = serverSocket.accept();
                } catch (IOException e) {
                    // The server was closed.
                    return;
                }
                startThread(() -> serve(socket));
            }
        });
    }

    /**
     * Create a provider for 'tls-server-end-point'.
     *
     * @param hashAlgorithm the hash algorithm.
     * @return the provider.
     */
    public static ChannelBindingDataProvider hashOfCertificate(String hashAlgorithm) {
        return sslSocket -> MessageDigest.getInstance(hashAlgorithm)
                        .digest(sslSocket.getSession().getLocalCertificates()[0].getEncoded());
    }

    public void setMechanisms(String... mechanisms) {
        this.mechanisms = Arrays.asList(mechanisms);
    }

    public void setChannelBindingTypes(String... channelBindingTypes) {
        this.channelBindingTypes = Arrays.asList(channelBindingTypes);
    }

    /**
     * Get the authentication attempts so far, and forget them.
     *
     * @return the mechanism and the GS2 channel binding flag of every attempt, separated by a space.
     */
    public List<String> getAttempts() {
        synchronized (attempts) {
            List<String> result = new ArrayList<>(attempts);
            attempts.clear();
            return result;
        }
    }

    /**
     * Get the unexpected failures of the server.
     *
     * @return the failures.
     */
    public List<Exception> getFailures() {
        return failures;
    }

    /**
     * Create a client for this server. All clients of a server must be of the same kind, as the server verifies that they
     * use SASL2 if, and only if, they are supposed to.
     *
     * @param clientKind the kind of the client.
     * @return the connection of the client, which is not yet connected.
     */
    public AbstractXMPPConnection createClient(ClientKind clientKind) {
        expectSasl2 = clientKind == ClientKind.MODULAR_SASL2;

        if (clientKind == ClientKind.LEGACY) {
            return new XMPPTCPConnection(configure(XMPPTCPConnectionConfiguration.builder()).build());
        }

        ModularXmppClientToServerConnectionConfiguration.Builder builder = configure(
                        ModularXmppClientToServerConnectionConfiguration.builder())
                        .removeAllModules()
                        .addModule(XmppTcpTransportModuleDescriptor.class);
        if (clientKind == ClientKind.MODULAR_SASL2) {
            builder.addModule(Sasl2ModuleDescriptor.class);
        }
        return new ModularXmppClientToServerConnection(builder.build());
    }

    private <B extends ConnectionConfiguration.Builder<B, ?>> B configure(B builder) {
        try {
            return builder.setXmppDomain("example.org")
                            .setUsernameAndPassword(USERNAME, PASSWORD)
                            .setHostAddress(serverSocket.getInetAddress())
                            .setPort(serverSocket.getLocalPort())
                            .setCustomX509TrustManager(TLSUtils.ACCEPT_ALL_TRUST_MANAGER)
                            .setHostnameVerifier((hostname, session) -> true)
                            .setSendPresence(false);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Override
    public void close() throws IOException {
        serverSocket.close();
    }

    private static void startThread(Runnable runnable) {
        Thread thread = new Thread(runnable, "Channel Binding Test Server");
        thread.setDaemon(true);
        thread.start();
    }

    private void serve(Socket socket) {
        try (Socket plainSocket = socket) {
            Stream plainStream = new Stream(plainSocket);
            plainStream.expect("<stream:stream [^>]*>");
            plainStream.send(STREAM_OPEN + "<stream:features><starttls xmlns='" + TLS_NAMESPACE
                            + "'><required/></starttls></stream:features>");
            plainStream.expect("<starttls [^>]*>");
            plainStream.send("<proceed xmlns='" + TLS_NAMESPACE + "'/>");

            try (SSLSocket sslSocket = (SSLSocket) sslContext.getSocketFactory().createSocket(plainSocket,
                            plainSocket.getInetAddress().getHostAddress(), plainSocket.getPort(), true)) {
                sslSocket.setUseClientMode(false);
                sslSocket.startHandshake();
                serve(sslSocket, new Stream(sslSocket));
            }
        } catch (IOException e) {
            // The client closed the connection.
        } catch (Exception e) {
            failures.add(e);
        }
    }

    private void serve(SSLSocket sslSocket, Stream stream) throws Exception {
        stream.expect("<stream:stream [^>]*>");
        stream.send(STREAM_OPEN + getFeatures());

        boolean sasl2;
        do {
            Matcher matcher = stream.expect("<(auth|authenticate) [^>]*>.*?</\\1>|</stream:stream>");
            if (matcher.group(1) == null) {
                stream.send("</stream:stream>");
                return;
            }
            sasl2 = matcher.group(1).equals("authenticate");
            if (sasl2 != expectSasl2) {
                throw new IllegalStateException("Unexpected <" + matcher.group(1) + "/>");
            }
        } while (!authenticate(sslSocket, stream, stream.getLast(), sasl2));

        if (!sasl2) {
            stream.expect("<stream:stream [^>]*>");
            stream.send(STREAM_OPEN);
        }
        stream.send("<stream:features><bind xmlns='" + BIND_NAMESPACE + "'/></stream:features>");

        String id = stream.expect("<iq [^>]*id='([^']+)'[^>]*>.*?</iq>").group(1);
        stream.send("<iq type='result' id='" + id + "'><bind xmlns='" + BIND_NAMESPACE + "'><jid>" + USERNAME
                        + "@example.org/test</jid></bind></iq>");
        stream.expect("</stream:stream>");
        stream.send("</stream:stream>");
    }

    private String getFeatures() {
        StringBuilder mechanismElements = new StringBuilder();
        for (String mechanism : mechanisms) {
            mechanismElements.append("<mechanism>").append(mechanism).append("</mechanism>");
        }

        StringBuilder features = new StringBuilder("<stream:features>");
        features.append("<mechanisms xmlns='" + SASL_NAMESPACE + "'>").append(mechanismElements).append("</mechanisms>");
        // Clients without support for SASL2 ignore this.
        features.append("<authentication xmlns='" + SASL2_NAMESPACE + "'>").append(mechanismElements)
                        .append("</authentication>");
        if (!channelBindingTypes.isEmpty()) {
            features.append("<sasl-channel-binding xmlns='urn:xmpp:sasl-cb:0'>");
            for (String channelBindingType : channelBindingTypes) {
                features.append("<channel-binding type='").append(channelBindingType).append("'/>");
            }
            features.append("</sasl-channel-binding>");
        }
        return features.append("</stream:features>").toString();
    }

    private boolean authenticate(SSLSocket sslSocket, Stream stream, String authElement, boolean sasl2) throws Exception {
        final String namespace = sasl2 ? SASL2_NAMESPACE : SASL_NAMESPACE;
        final String mechanism = find("mechanism='([^']*)'", authElement);
        final String clientFirst = decode(find(sasl2 ? "<initial-response>([^<]*)<" : "<auth [^>]*>([^<]*)<", authElement));
        if (!mechanism.startsWith("SCRAM-")) {
            attempts.add(mechanism);
            return fail(stream, namespace);
        }

        final int gs2HeaderEnd = clientFirst.indexOf("n=");
        final String gs2Header = clientFirst.substring(0, gs2HeaderEnd);
        final String clientFirstBare = clientFirst.substring(gs2HeaderEnd);
        final String cbindFlag = gs2Header.substring(0, gs2Header.indexOf(','));
        attempts.add(mechanism + " " + cbindFlag);

        final byte[] salt = "salt".getBytes(StandardCharsets.UTF_8);
        final int iterations = 4096;
        final String serverFirst = "r=" + find(",r=(.*)", clientFirstBare) + "server,s=" + Base64.encodeToString(salt)
                        + ",i=" + iterations;
        stream.send("<challenge xmlns='" + namespace + "'>" + encode(serverFirst) + "</challenge>");
        final String clientFinal = decode(stream.expect("<response [^>]*>([^<]*)</response>").group(1));
        final String clientFinalWithoutProof = clientFinal.substring(0, clientFinal.lastIndexOf(",p="));

        byte[] channelBindingData = new byte[0];
        if (cbindFlag.equals("p=tls-server-end-point")) {
            channelBindingData = tlsServerEndPoint.getChannelBindingData(sslSocket);
        } else if (cbindFlag.equals("p=tls-exporter")) {
            channelBindingData = tlsExporter.getChannelBindingData(sslSocket);
        }
        final String expectedChannelBinding = Base64.encodeToString(
                        ByteUtils.concat(gs2Header.getBytes(StandardCharsets.UTF_8), channelBindingData));

        final byte[] saltedPassword = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(new PBEKeySpec(PASSWORD.toCharArray(), salt, iterations, 256)).getEncoded();
        final byte[] clientKey = hmac(saltedPassword, "Client Key");
        final String authMessage = clientFirstBare + "," + serverFirst + "," + clientFinalWithoutProof;
        final byte[] clientProof = hmac(MessageDigest.getInstance("SHA-256").digest(clientKey), authMessage);
        for (int i = 0; i < clientProof.length; i++) {
            clientProof[i] ^= clientKey[i];
        }

        final boolean channelBindingSupported = !channelBindingTypes.isEmpty()
                        || mechanisms.contains("SCRAM-SHA-256-PLUS");
        if ((cbindFlag.equals("y") && channelBindingSupported)
                        || mechanism.endsWith("-PLUS") != cbindFlag.startsWith("p=")
                        || !clientFinalWithoutProof.startsWith("c=" + expectedChannelBinding + ",")
                        || !clientFinal.endsWith(",p=" + Base64.encodeToString(clientProof))) {
            return fail(stream, namespace);
        }

        final String serverFinal = encode("v=" + Base64.encodeToString(
                        hmac(hmac(saltedPassword, "Server Key"), authMessage)));
        if (sasl2) {
            stream.send("<success xmlns='" + namespace + "'><additional-data>" + serverFinal + "</additional-data>"
                            + "<authorization-identifier>" + USERNAME + "@example.org</authorization-identifier></success>");
        } else {
            stream.send("<success xmlns='" + namespace + "'>" + serverFinal + "</success>");
        }
        return true;
    }

    private static boolean fail(Stream stream, String namespace) throws IOException {
        stream.send("<failure xmlns='" + namespace + "'><not-authorized xmlns='" + SASL_NAMESPACE + "'/></failure>");
        return false;
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String string) {
        return Base64.encodeToString(string.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String string) {
        return new String(Base64.decode(string), StandardCharsets.UTF_8);
    }

    private static String find(String regex, String string) {
        Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(string);
        if (!matcher.find()) {
            throw new IllegalArgumentException("'" + regex + "' not found in '" + string + "'");
        }
        return matcher.group(1);
    }

    private static final class Stream {
        private final InputStream inputStream;
        private final OutputStream outputStream;
        private final StringBuilder received = new StringBuilder();
        private String last;

        private Stream(Socket socket) throws IOException {
            inputStream = socket.getInputStream();
            outputStream = socket.getOutputStream();
        }

        /**
         * Wait until the client sent something matching the given regular expression.
         *
         * @param regex the regular expression.
         * @return the matcher of the match.
         * @throws IOException if the client closed the connection.
         */
        private Matcher expect(String regex) throws IOException {
            Pattern pattern = Pattern.compile(regex, Pattern.DOTALL);
            while (true) {
                Matcher matcher = pattern.matcher(received.toString());
                if (matcher.find()) {
                    last = matcher.group();
                    received.delete(0, matcher.end());
                    return matcher;
                }

                // Read single bytes, as nothing which belongs to the TLS handshake must be read from the plain socket.
                int b = inputStream.read();
                if (b < 0) {
                    throw new IOException("End of stream");
                }
                received.append((char) b);
            }
        }

        private String getLast() {
            return last;
        }

        private void send(String string) throws IOException {
            outputStream.write(string.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
        }
    }
}
