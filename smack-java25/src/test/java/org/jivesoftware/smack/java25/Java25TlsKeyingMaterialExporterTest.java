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
package org.jivesoftware.smack.java25;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.ServiceLoader;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import org.jivesoftware.smack.internal.TlsKeyingMaterial;
import org.jivesoftware.smack.test.util.ServerSslContext;
import org.jivesoftware.smack.util.TLSUtils;
import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

import org.junit.jupiter.api.Test;

public class Java25TlsKeyingMaterialExporterTest {

    private static final String LABEL = "EXPORTER-Channel-Binding";

    @Test
    public void isFoundViaServiceLoader() {
        TlsKeyingMaterialExporter exporter = ServiceLoader.load(TlsKeyingMaterialExporter.class).findFirst().orElseThrow();
        assertInstanceOf(Java25TlsKeyingMaterialExporter.class, exporter);
        assertTrue(TlsKeyingMaterial.isExporterAvailable());
    }

    @Test
    public void bothSidesExportTheSame() throws Exception {
        SSLContext clientSslContext = SSLContext.getInstance("TLS");
        clientSslContext.init(null, new TrustManager[] { TLSUtils.ACCEPT_ALL_TRUST_MANAGER }, null);

        try (SSLServerSocket serverSocket = (SSLServerSocket) ServerSslContext.create().getServerSocketFactory()
                        .createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            FutureTask<byte[]> server = new FutureTask<>(() -> {
                try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                    socket.startHandshake();
                    byte[] keyingMaterial = TlsKeyingMaterial.export(socket, LABEL, new byte[0], 32);
                    // Wait for the client.
                    assertEquals(-1, socket.getInputStream().read());
                    return keyingMaterial;
                }
            });
            Thread.ofPlatform().daemon().start(server);

            byte[] keyingMaterial, otherKeyingMaterial;
            try (SSLSocket socket = (SSLSocket) clientSslContext.getSocketFactory()
                            .createSocket(serverSocket.getInetAddress(), serverSocket.getLocalPort())) {
                socket.startHandshake();
                assertEquals(TLSUtils.PROTO_TLSV1_3, socket.getSession().getProtocol());
                keyingMaterial = TlsKeyingMaterial.export(socket, LABEL, new byte[0], 32);
                otherKeyingMaterial = TlsKeyingMaterial.export(socket, "EXPORTER-Other", new byte[0], 32);
            }

            assertEquals(32, keyingMaterial.length);
            assertArrayEquals(server.get(30, TimeUnit.SECONDS), keyingMaterial);
            assertFalse(Arrays.equals(keyingMaterial, otherKeyingMaterial));
        }
    }

    @Test
    public void failsWithoutHandshake() throws Exception {
        SSLEngine sslEngine = SSLContext.getDefault().createSSLEngine();
        assertThrows(SSLException.class,
                        () -> new Java25TlsKeyingMaterialExporter().exportKeyingMaterial(sslEngine, LABEL, new byte[0], 32));
        assertNull(TlsKeyingMaterial.export(sslEngine, LABEL, new byte[0], 32));
    }
}
