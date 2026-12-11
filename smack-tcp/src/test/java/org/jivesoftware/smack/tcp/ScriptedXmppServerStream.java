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
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The server side of a XMPP stream, which is scripted by a test: the test states what it expects to receive from the
 * client and what the server sends.
 */
final class ScriptedXmppServerStream implements AutoCloseable {

    static final String SASL_NAMESPACE = "urn:ietf:params:xml:ns:xmpp-sasl";

    static final String BIND_NAMESPACE = "urn:ietf:params:xml:ns:xmpp-bind";

    private static final long TIMEOUT_MILLIS = 30_000;

    private static final String STREAM_OPEN = "<stream:stream xmlns='jabber:client'"
                    + " xmlns:stream='http://etherx.jabber.org/streams' from='example.org' id='test' version='1.0'>";

    private final Socket socket;

    /**
     * What the client sent so far. The stream elements used in the tests consist only of ASCII characters.
     */
    private final StringBuilder received = new StringBuilder();

    /**
     * The position in {@link #received} up to which the received data was consumed by the test.
     */
    private int consumed;

    private boolean endOfStream;

    private ScriptedXmppServerStream(Socket socket) {
        this.socket = socket;

        Thread readerThread = new Thread(() -> {
            byte[] buffer = new byte[8 * 1024];
            try {
                InputStream inputStream = socket.getInputStream();
                int read;
                while ((read = inputStream.read(buffer)) >= 0) {
                    String string = new String(buffer, 0, read, StandardCharsets.UTF_8);
                    synchronized (received) {
                        received.append(string);
                        received.notifyAll();
                    }
                }
            } catch (IOException e) {
                // The socket was closed.
            } finally {
                synchronized (received) {
                    endOfStream = true;
                    received.notifyAll();
                }
            }
        }, "Scripted XMPP Server Stream Reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    /**
     * Accept the next connection. This does not wait forever: if the client does not connect in time, for example
     * because it failed before it opened its connection, then an {@link AssertionError} is thrown.
     *
     * @param serverSocket the server socket.
     * @return the server side of the accepted connection.
     * @throws IOException if an I/O error occurs.
     */
    static ScriptedXmppServerStream accept(ServerSocket serverSocket) throws IOException {
        serverSocket.setSoTimeout((int) TIMEOUT_MILLIS);
        Socket socket;
        try {
            socket = serverSocket.accept();
        } catch (SocketTimeoutException e) {
            throw new AssertionError("Timeout while waiting for the client to connect", e);
        }
        return new ScriptedXmppServerStream(socket);
    }

    /**
     * Wait until the client sent something matching the given regular expression. Everything the client sent before
     * the match is skipped.
     *
     * @param regex the regular expression.
     * @return the matcher of the match.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    Matcher expect(String regex) throws InterruptedException {
        Pattern pattern = Pattern.compile(regex, Pattern.DOTALL);
        final long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        synchronized (received) {
            while (true) {
                Matcher matcher = pattern.matcher(received);
                if (matcher.find(consumed)) {
                    consumed = matcher.end();
                    return matcher;
                }

                long remaining = deadline - System.currentTimeMillis();
                if (endOfStream || remaining <= 0) {
                    String reason = endOfStream ? "End of stream" : "Timeout";
                    throw new AssertionError(reason + " while waiting for '" + regex + "'. Received and not consumed: '"
                                    + received.substring(consumed) + "'");
                }
                received.wait(remaining);
            }
        }
    }

    /**
     * Wait until the client sent the given string. Everything the client sent before the string is skipped.
     *
     * @param string the expected string.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    void expectString(String string) throws InterruptedException {
        expect(Pattern.quote(string));
    }

    /**
     * Wait until the client closed the TCP connection, that is, until reading from it reached its end or failed, for
     * example because the client reset it. This does not wait for the closing stream element of the client.
     *
     * @throws InterruptedException if the calling thread was interrupted.
     */
    void expectEndOfStream() throws InterruptedException {
        final long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        synchronized (received) {
            while (!endOfStream) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    throw new AssertionError("Timeout while waiting for the client to close the TCP connection."
                                    + " Received and not consumed: '" + received.substring(consumed) + "'");
                }
                received.wait(remaining);
            }
        }
    }

    /**
     * Check if the client sent the given string at any time.
     *
     * @param string the string to look for.
     * @return <code>true</code> if the client sent the string.
     */
    boolean hasReceived(String string) {
        return countReceived(string) > 0;
    }

    /**
     * Count how often the client sent the given string.
     *
     * @param string the string to look for.
     * @return the number of occurrences of the string in what the client sent.
     */
    int countReceived(String string) {
        int count = 0;
        synchronized (received) {
            for (int index = received.indexOf(string); index >= 0; index = received.indexOf(string, index + 1)) {
                count++;
            }
        }
        return count;
    }

    void send(String string) throws IOException {
        OutputStream outputStream = socket.getOutputStream();
        outputStream.write(string.getBytes(StandardCharsets.UTF_8));
        outputStream.flush();
    }

    /**
     * Wait for the stream open of the client and respond with the server's stream open and the given stream features.
     *
     * @param features the stream features.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws IOException if an I/O error occurs.
     */
    void openStream(String features) throws InterruptedException, IOException {
        expect("<stream:stream [^>]*>");
        send(STREAM_OPEN + "<stream:features>" + features + "</stream:features>");
    }

    /**
     * Perform the connect and the SASL ANONYMOUS authentication with the client. After this, the client is
     * authenticated and has received the given stream features.
     *
     * @param featuresAfterAuthentication the stream features the server announces after the authentication.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws IOException if an I/O error occurs.
     */
    void connectAndAuthenticate(String featuresAfterAuthentication) throws InterruptedException, IOException {
        openStream("<mechanisms xmlns='" + SASL_NAMESPACE + "'><mechanism>ANONYMOUS</mechanism></mechanisms>");

        expect("<auth [^>]*mechanism='ANONYMOUS'[^>]*>");
        send("<success xmlns='" + SASL_NAMESPACE + "'/>");

        openStream(featuresAfterAuthentication);
    }

    /**
     * Wait for the resource binding request of the client and bind the given JID.
     *
     * @param jid the JID to bind.
     * @throws InterruptedException if the calling thread was interrupted.
     * @throws IOException if an I/O error occurs.
     */
    void bindResource(String jid) throws InterruptedException, IOException {
        String id = expectBindRequest();
        send("<iq type='result' id='" + id + "'><bind xmlns='" + BIND_NAMESPACE + "'><jid>" + jid + "</jid></bind></iq>");
    }

    /**
     * Wait for the resource binding request of the client, without responding to it.
     *
     * @return the ID of the request.
     * @throws InterruptedException if the calling thread was interrupted.
     */
    String expectBindRequest() throws InterruptedException {
        Matcher bindRequest = expect("<iq [^>]*id='([^']+)'[^>]*>\\s*<bind xmlns='" + BIND_NAMESPACE + "'.*?</iq>");
        return bindRequest.group(1);
    }

    /**
     * Close the TCP connection, without closing the stream.
     */
    @Override
    public void close() throws IOException {
        socket.close();
    }
}
