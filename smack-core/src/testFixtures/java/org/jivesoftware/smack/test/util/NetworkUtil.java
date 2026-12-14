/*
 *
 * Copyright 2016-2019 Florian Schmaus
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
package org.jivesoftware.smack.test.util;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.logging.Level;
import java.util.logging.Logger;

public class NetworkUtil {

    private static final Logger LOGGER = Logger.getLogger(NetworkUtil.class.getName());

    public static ServerSocket getSocketOnLoopback() throws IOException {
        final InetAddress loopbackAddress = InetAddress.getLoopbackAddress();
        final int portMin = 1024;
        final int portMax = (1 << 16) - 1;
        final int backlog = 1;

        ServerSocket serverSocket = null;
        for (int port = portMin; port <= portMax; port++) {
            try {
                serverSocket = new ServerSocket(port, backlog, loopbackAddress);
                break;
            } catch (BindException e) {
                LOGGER.log(Level.FINEST, "Could not bind port " + port + ", trying next", e);
            }
        }

        if (serverSocket == null) {
            throw new IOException("Could not bind any port between " + portMin + " and " + portMax
                            + " on loopback address" + loopbackAddress);
        }

        return serverSocket;
    }

    /**
     * Returns a socket bound to an ephemeral port on the loopback address that does not listen. Connection attempts to
     * that port are refused, and as long as the socket is not closed, no other socket can listen on the port. Use it as
     * the address of a host that is known to be unreachable, instead of a fixed port that something else may listen on.
     *
     * @return a bound, not listening socket on the loopback address.
     * @throws IOException if the socket could not be bound.
     */
    public static Socket getRefusingSocketOnLoopback() throws IOException {
        Socket socket = new Socket();
        try {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        return socket;
    }
}
