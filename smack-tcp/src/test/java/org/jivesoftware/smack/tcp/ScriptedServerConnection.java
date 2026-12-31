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

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * The server side of a single connection to a scripted XMPP server, which only supports SASL ANONYMOUS. The methods
 * expect that the client sends certain elements, and block until it did so.
 */
final class ScriptedServerConnection implements Closeable {

    private static final Logger LOGGER = Logger.getLogger(ScriptedServerConnection.class.getName());

    static final String STARTTLS = "<starttls xmlns='urn:ietf:params:xml:ns:xmpp-tls'/>";
    static final String MECHANISMS = "<mechanisms xmlns='urn:ietf:params:xml:ns:xmpp-sasl'>"
                    + "<mechanism>ANONYMOUS</mechanism></mechanisms>";
    static final String SASL_FAILURE = "<failure xmlns='urn:ietf:params:xml:ns:xmpp-sasl'><not-authorized/></failure>";
    static final String STREAM_ERROR = "<stream:error><conflict xmlns='urn:ietf:params:xml:ns:xmpp-streams'/></stream:error>";
    static final String BIND_AND_SM = "<bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'/><sm xmlns='urn:xmpp:sm:3'/>";

    private static final String STREAM_OPEN = "<stream:stream xmlns='jabber:client'"
                    + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>";

    interface Script {
        void run(ScriptedServerConnection serverConnection) throws Exception;
    }

    private final Socket tcpSocket;

    /**
     * The TCP socket, or the TLS socket on top of it once TLS is established.
     */
    private Socket socket;

    /**
     * The streams of the socket, or the ones which compress and decompress on top of them once compression is enabled.
     */
    private InputStream inputStream;
    private OutputStream outputStream;

    private ScriptedServerConnection(Socket tcpSocket) throws IOException {
        this.tcpSocket = tcpSocket;
        setSocket(tcpSocket);
        tcpSocket.setSoTimeout(30_000);
    }

    private void setSocket(Socket socket) throws IOException {
        this.socket = socket;
        inputStream = socket.getInputStream();
        outputStream = socket.getOutputStream();
    }

    /**
     * Accept a connection and run the given script with it, in a thread of its own.
     *
     * @param serverSocket the server socket.
     * @param script the script.
     * @return a future task returning the connection once the script finished.
     */
    static FutureTask<ScriptedServerConnection> accept(ServerSocket serverSocket, Script script) {
        FutureTask<ScriptedServerConnection> server = new FutureTask<>(() -> {
            ScriptedServerConnection serverConnection = new ScriptedServerConnection(serverSocket.accept());
            try {
                script.run(serverConnection);
            } catch (Exception | AssertionError e) {
                // Do not let the client wait for an answer until the reply timeout, and make the reason visible, as the
                // test likely fails in connect() or login(), before it asks for the result of this task.
                LOGGER.log(Level.SEVERE, "The script of the server failed", e);
                serverConnection.close();
                throw e;
            }
            return serverConnection;
        });
        Thread thread = new Thread(server, "Scripted Server");
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    String expect(String string) throws IOException {
        return XmppTcpTransportModuleTest.readUntil(inputStream, string);
    }

    /**
     * Read what the client sends, until it did not send anything for a moment, or closed the connection.
     *
     * @return what the client sent.
     * @throws IOException if an I/O error occurs.
     */
    String readAvailable() throws IOException {
        final ByteArrayOutputStream available = new ByteArrayOutputStream();
        final int soTimeout = socket.getSoTimeout();
        socket.setSoTimeout(500);
        try {
            readUntilClosed(available);
        } catch (SocketTimeoutException e) {
            LOGGER.log(Level.FINE, "The client does not send anything right now", e);
        } finally {
            socket.setSoTimeout(soTimeout);
        }
        return new String(available.toByteArray(), StandardCharsets.UTF_8);
    }

    /**
     * Read what the client sends until it closes the connection.
     *
     * @return what the client sent.
     * @throws IOException if an I/O error occurs, including that the client does not close the connection in time.
     */
    String readUntilClosed() throws IOException {
        final ByteArrayOutputStream read = new ByteArrayOutputStream();
        readUntilClosed(read);
        return new String(read.toByteArray(), StandardCharsets.UTF_8);
    }

    private void readUntilClosed(ByteArrayOutputStream destination) throws IOException {
        byte[] buffer = new byte[8192];
        int length;
        try {
            while ((length = inputStream.read(buffer)) >= 0) {
                destination.write(buffer, 0, length);
            }
        } catch (SocketException e) {
            LOGGER.log(Level.FINE, "The client closed the connection before it read everything", e);
        }
    }

    void send(String data) throws IOException {
        outputStream.write(data.getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    void expectStreamOpen() throws IOException {
        expect("<stream:stream");
        expect(">");
    }

    void sendStreamOpen(String features) throws IOException {
        sendStreamOpenWithoutFeatures();
        sendFeatures(features);
    }

    void sendStreamOpenWithoutFeatures() throws IOException {
        send(STREAM_OPEN);
    }

    void sendFeatures(String features) throws IOException {
        send("<stream:features>" + features + "</stream:features>");
    }

    void openStream(String features) throws IOException {
        expectStreamOpen();
        sendStreamOpen(features);
    }

    void establishTls(SSLContext sslContext) throws IOException {
        openStream(STARTTLS);
        proceedWithTls(sslContext, "");
    }

    /**
     * Wait for the client to request TLS and establish it.
     *
     * @param sslContext the SSL context.
     * @param plainText what is sent, without TLS, together with the permission to proceed.
     * @throws IOException if an I/O error occurs.
     */
    void proceedWithTls(SSLContext sslContext, String plainText) throws IOException {
        expect("<starttls");
        expect(">");
        send("<proceed xmlns='urn:ietf:params:xml:ns:xmpp-tls'/>" + plainText);
        SSLSocket sslSocket = (SSLSocket) sslContext.getSocketFactory().createSocket(socket,
                        socket.getInetAddress().getHostAddress(), socket.getPort(), true);
        sslSocket.setUseClientMode(false);
        sslSocket.startHandshake();
        setSocket(sslSocket);
    }

    /**
     * Compress everything that is sent from now on, and expect that the client does the same.
     */
    void startCompression() {
        inputStream = new InflaterInputStream(inputStream);
        outputStream = new DeflaterOutputStream(outputStream, new Deflater(), true);
    }

    /**
     * Send the given data, start the compression, and send the given compressed data together with the uncompressed one, so
     * that the client is able to read both at once.
     *
     * @param data the data that is not compressed.
     * @param compressedData the data that is compressed.
     * @throws IOException if an I/O error occurs.
     */
    void sendAndStartCompression(String data, String compressedData) throws IOException {
        outputStream = new BufferedOutputStream(outputStream, 64 * 1024);
        outputStream.write(data.getBytes(StandardCharsets.UTF_8));
        startCompression();
        send(compressedData);
    }

    void expectAuth() throws IOException {
        expect("<auth");
        if (!expect(">").endsWith("/>")) {
            expect("</auth>");
        }
    }

    /**
     * Let the client authenticate with SASL2, and respond with the given content of the success element.
     *
     * @param inlineFeatures the features which can be negotiated inline.
     * @param successContent the content of the success element.
     * @param afterSuccess what is sent together with, but after, the success element.
     * @return the authenticate element of the client.
     * @throws IOException if an I/O error occurs.
     */
    String authenticateWithSasl2(String inlineFeatures, String successContent, String afterSuccess) throws IOException {
        openStreamWithSasl2(inlineFeatures);
        return acceptSasl2Authentication(successContent, afterSuccess);
    }

    void openStreamWithSasl2(String inlineFeatures) throws IOException {
        openStream("<authentication xmlns='urn:xmpp:sasl:2'><mechanism>ANONYMOUS</mechanism><inline>" + inlineFeatures
                        + "</inline></authentication>");
    }

    String acceptSasl2Authentication(String successContent, String afterSuccess) throws IOException {
        String authenticate = expect("</authenticate>");
        send("<success xmlns='urn:xmpp:sasl:2'><authorization-identifier>alice@example.org/bind2</authorization-identifier>"
                        + successContent + "</success>" + afterSuccess);
        return authenticate;
    }

    void authenticate() throws IOException {
        authenticate(BIND_AND_SM);
    }

    /**
     * Let the client authenticate.
     *
     * @param features the stream features which are announced after the authentication.
     * @throws IOException if an I/O error occurs.
     */
    void authenticate(String features) throws IOException {
        openStream(MECHANISMS);
        expectAuth();
        send("<success xmlns='urn:ietf:params:xml:ns:xmpp-sasl'/>");
        openStream(features);
    }

    /**
     * Reject the authentication and let the client close the stream.
     *
     * @throws IOException if an I/O error occurs.
     */
    void rejectAuthentication() throws IOException {
        openStream(MECHANISMS);
        expectAuth();
        send(SASL_FAILURE);
        expect("</stream:stream>");
        send("</stream:stream>");
    }

    /**
     * Let the client log in and enable stream management, with a new stream that can be resumed.
     *
     * @param smId the ID of the stream.
     * @throws IOException if an I/O error occurs.
     */
    void login(String smId) throws IOException {
        loginWithoutSm();
        enableSm(smId);
    }

    void enableSm(String smId) throws IOException {
        expect("<enable");
        expect(">");
        send("<enabled xmlns='urn:xmpp:sm:3' id='" + smId + "' resume='true'/>");
    }

    void loginWithoutSmResumption() throws IOException {
        loginWithoutSm();
        expect("<enable");
        expect(">");
        send("<enabled xmlns='urn:xmpp:sm:3'/>");
    }

    void loginWithoutSm() throws IOException {
        authenticate();
        bind();
    }

    void bind() throws IOException {
        String bindRequest = expect("</iq>");
        int idStart = bindRequest.indexOf(" id='") + " id='".length();
        String id = bindRequest.substring(idStart, bindRequest.indexOf('\'', idStart));
        send("<iq type='result' id='" + id + "'><bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'>"
                        + "<jid>alice@example.org/test</jid></bind></iq>");
    }

    /**
     * Let the client log in and resume a stream, of which the server did not handle any stanza.
     *
     * @param smId the ID of the stream.
     * @throws IOException if an I/O error occurs.
     */
    void loginAndResume(String smId) throws IOException {
        loginAndExpectResume(smId);
        send("<resumed xmlns='urn:xmpp:sm:3' h='0' previd='" + smId + "'/>");
    }

    /**
     * Let the client log in, refuse to resume a stream, and let the client enable stream management with a new one.
     *
     * @param smId the ID of the stream the client wants to resume.
     * @param newSmId the ID of the new stream.
     * @throws IOException if an I/O error occurs.
     */
    void loginAndRefuseResumption(String smId, String newSmId) throws IOException {
        loginAndExpectResume(smId);
        send("<failed xmlns='urn:xmpp:sm:3'><item-not-found xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/></failed>");
        bind();
        enableSm(newSmId);
    }

    void loginAndExpectResume(String smId) throws IOException {
        authenticate();
        expect("<resume");
        String resume = expect(">");
        if (!resume.contains("previd='" + smId + "'")) {
            throw new IOException("The client wants to resume another stream: " + resume);
        }
    }

    /**
     * Close the TCP connection, without closing the stream or TLS first. Note that closing the TLS socket would wait for
     * the client to close its side too.
     */
    @Override
    public void close() throws IOException {
        tcpSocket.close();
    }
}
