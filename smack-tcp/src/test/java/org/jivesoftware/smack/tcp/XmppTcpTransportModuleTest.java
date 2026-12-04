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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.StanzaCollector;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnection;
import org.jivesoftware.smack.c2s.ModularXmppClientToServerConnectionConfiguration;
import org.jivesoftware.smack.filter.StanzaTypeFilter;
import org.jivesoftware.smack.packet.Message;
import org.jivesoftware.smack.packet.Stanza;
import org.jivesoftware.smack.packet.StanzaBuilder;
import org.jivesoftware.smack.test.util.SmackTestSuite;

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
