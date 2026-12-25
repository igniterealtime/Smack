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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.jivesoftware.smack.ConnectionConfiguration.SecurityMode;
import org.jivesoftware.smack.ConnectionListener;
import org.jivesoftware.smack.packet.Nonza;
import org.jivesoftware.smack.packet.XmlEnvironment;
import org.jivesoftware.smack.test.util.LogRecordCounter;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests of the writer thread of {@link XMPPTCPConnection}, with a connection which is logged in to a scripted server
 * on the loopback interface.
 */
// A connection which is no longer written would otherwise block a test forever.
@Timeout(120)
public class XMPPTCPConnectionWriterTest extends SmackTestSuite {

    /**
     * An error, in contrast to an exception, which is thrown while an outgoing element is serialized, ends the writer
     * thread too. It must be reported as connection error, as otherwise the connection would stay connected, while
     * nothing is written any more.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorInWriterThreadIsReportedAsConnectionError() throws Exception {
        final AssertionError serializationError = new AssertionError("Deliberately thrown by test");

        try (ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                        LogRecordCounter severeLogRecords = LogRecordCounter.attachTo(XMPPTCPConnection.class, Level.SEVERE)) {
            FutureTask<Socket> server = XmppTcpTransportModuleTest.acceptAndLogin(serverSocket);
            XMPPTCPConnection connection = createConnection(serverSocket);
            CompletableFuture<Exception> connectionClosedOnError = new CompletableFuture<>();
            connection.addConnectionListener(new ConnectionListener() {
                @Override
                public void connectionClosedOnError(Exception e) {
                    connectionClosedOnError.complete(e);
                }
            });
            try {
                connection.connect();
                connection.login();
                try (Socket socket = server.get(30, TimeUnit.SECONDS)) {
                    assertTrue(socket.isConnected());
                    connection.sendNonza(new Nonza() {
                        @Override
                        public String getElementName() {
                            return "throwing";
                        }

                        @Override
                        public String getNamespace() {
                            return "https://igniterealtime.org/projects/smack/test/writer";
                        }

                        @Override
                        public CharSequence toXML(XmlEnvironment xmlEnvironment) {
                            throw serializationError;
                        }
                    });

                    Exception exception = connectionClosedOnError.get(30, TimeUnit.SECONDS);
                    assertInstanceOf(IllegalStateException.class, exception);
                    assertSame(serializationError, exception.getCause());
                    assertFalse(connection.isConnected());

                    boolean errorWasLogged = false;
                    for (LogRecord logRecord : severeLogRecords.getRecords()) {
                        errorWasLogged |= serializationError.equals(logRecord.getThrown());
                    }
                    assertTrue(errorWasLogged);
                }
            } finally {
                connection.instantShutdown();
            }
        }
    }

    private static XMPPTCPConnection createConnection(ServerSocket serverSocket) throws IOException {
        XMPPTCPConnectionConfiguration configuration = XMPPTCPConnectionConfiguration.builder()
                        .setXmppDomain("example.org")
                        .performSaslAnonymousAuthentication()
                        .setHostAddress(serverSocket.getInetAddress())
                        .setPort(serverSocket.getLocalPort())
                        .setSecurityMode(SecurityMode.disabled)
                        .setSendPresence(false)
                        .build();
        XMPPTCPConnection connection = new XMPPTCPConnection(configuration);
        // The machine may be loaded, do not let connect() and login() fail because the scripted server was slow.
        connection.setReplyTimeout(30_000);
        return connection;
    }
}
