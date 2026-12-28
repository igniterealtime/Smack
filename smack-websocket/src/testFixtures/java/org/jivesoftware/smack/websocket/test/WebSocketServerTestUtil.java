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
package org.jivesoftware.smack.websocket.test;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

import org.jivesoftware.smack.util.SHA1;

/**
 * The server side of a WebSocket, just enough of it for testing.
 */
public class WebSocketServerTestUtil {

    /**
     * Performs the opening handshake with the client which connected to the given socket.
     *
     * @param socket the server side socket.
     * @throws IOException if an I/O error occurs.
     */
    public static void performOpeningHandshake(Socket socket) throws IOException {
        StringBuilder request = new StringBuilder();
        InputStream inputStream = socket.getInputStream();
        while (request.indexOf("\r\n\r\n") < 0) {
            int character = inputStream.read();
            if (character < 0) {
                throw new EOFException("Client closed the connection. Request so far: " + request);
            }
            request.append((char) character);
        }

        String key = null;
        for (String line : request.toString().split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:")) {
                key = line.substring(line.indexOf(':') + 1).trim();
            }
        }

        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: "
                        + Base64.getEncoder().encodeToString(SHA1.bytes(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
                        + "\r\n"
                        + "Sec-WebSocket-Protocol: xmpp\r\n\r\n";
        socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
    }

}
