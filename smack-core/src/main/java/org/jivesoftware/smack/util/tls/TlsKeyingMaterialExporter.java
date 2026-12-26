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
package org.jivesoftware.smack.util.tls;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Exports keying material of TLS connections, as specified by RFC 5705 and RFC 8446 § 7.5.
 * <p>
 * This is a Service Provider Interface (SPI), as the Java API Smack is built against does not allow to export keying
 * material. Implementations are looked up via {@link java.util.ServiceLoader}. Smack uses the first one that is
 * available. It is provided by
 * </p>
 * <ul>
 * <li><code>smack-java25</code>, for Java 25 or higher, and</li>
 * <li><code>smack-android31</code>, for Android 12 (API level 31) or higher.</li>
 * </ul>
 * <p>
 * Smack uses the keying material for the channel binding type 'tls-exporter' (RFC 9266) of the SASL mechanisms with
 * channel binding.
 * </p>
 *
 * @see <a href="https://www.rfc-editor.org/rfc/rfc5705">RFC 5705</a>
 * @see <a href="https://www.rfc-editor.org/rfc/rfc8446#section-7.5">RFC 8446 § 7.5</a>
 * @see <a href="https://www.rfc-editor.org/rfc/rfc9266">RFC 9266</a>
 */
public interface TlsKeyingMaterialExporter {

    /**
     * Check if this exporter can be used on the current platform.
     *
     * @return <code>true</code> if this exporter can be used.
     */
    boolean isAvailable();

    /**
     * Export keying material of the TLS connection of the given socket.
     *
     * @param sslSocket the socket, whose handshake is completed.
     * @param label the label.
     * @param context the context, which may be empty.
     * @param length the number of bytes to export.
     * @return the exported keying material.
     * @throws SSLException if the keying material could not be exported.
     */
    byte[] exportKeyingMaterial(SSLSocket sslSocket, String label, byte[] context, int length) throws SSLException;

    /**
     * Export keying material of the TLS connection of the given engine.
     *
     * @param sslEngine the engine, whose handshake is completed.
     * @param label the label.
     * @param context the context, which may be empty.
     * @param length the number of bytes to export.
     * @return the exported keying material.
     * @throws SSLException if the keying material could not be exported.
     */
    byte[] exportKeyingMaterial(SSLEngine sslEngine, String label, byte[] context, int length) throws SSLException;
}
