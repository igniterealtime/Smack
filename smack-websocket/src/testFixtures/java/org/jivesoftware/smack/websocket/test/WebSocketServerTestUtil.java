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

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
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

    private static final int FIN = 0x80;
    private static final int OPCODE_TEXT = 0x1;
    private static final int OPCODE_CLOSE = 0x8;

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

    /**
     * Sends a text message.
     *
     * @param socket the server side socket.
     * @param text the text to send.
     * @throws IOException if an I/O error occurs.
     */
    public static void sendText(Socket socket, String text) throws IOException {
        sendFrame(socket, OPCODE_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Sends a close frame.
     *
     * @param socket the server side socket.
     * @param statusCode the status code.
     * @param reason the reason.
     * @throws IOException if an I/O error occurs.
     */
    public static void sendClose(Socket socket, int statusCode, String reason) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(statusCode >> 8);
        payload.write(statusCode);
        payload.write(reason.getBytes(StandardCharsets.UTF_8));
        sendFrame(socket, OPCODE_CLOSE, payload.toByteArray());
    }

    private static void sendFrame(Socket socket, int opcode, byte[] payload) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(FIN | opcode);
        if (payload.length < 126) {
            frame.write(payload.length);
        } else {
            frame.write(126);
            frame.write(payload.length >> 8);
            frame.write(payload.length);
        }
        frame.write(payload);
        socket.getOutputStream().write(frame.toByteArray());
    }

    /**
     * Reads text messages, until there is one which contains the given string.
     *
     * @param socket the server side socket.
     * @param string the string to look for.
     * @throws IOException if an I/O error occurs, or if the client closed the WebSocket.
     */
    public static void readUntil(Socket socket, String string) throws IOException {
        DataInputStream inputStream = new DataInputStream(socket.getInputStream());
        while (true) {
            int opcode = inputStream.readUnsignedByte() & 0xf;
            // What the client sends is always masked.
            int length = inputStream.readUnsignedByte() & 0x7f;
            if (length == 126) {
                length = inputStream.readUnsignedShort();
            } else if (length == 127) {
                throw new IOException("Frame is too large");
            }
            byte[] mask = new byte[4];
            inputStream.readFully(mask);
            byte[] payload = new byte[length];
            inputStream.readFully(payload);
            for (int i = 0; i < length; i++) {
                payload[i] ^= mask[i % mask.length];
            }

            if (opcode == OPCODE_CLOSE) {
                throw new EOFException("The client closed the WebSocket while waiting for: " + string);
            }
            if (new String(payload, StandardCharsets.UTF_8).contains(string)) {
                return;
            }
        }
    }

}
