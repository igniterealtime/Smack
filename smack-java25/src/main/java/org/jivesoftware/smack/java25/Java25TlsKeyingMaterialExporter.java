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

import javax.net.ssl.ExtendedSSLSession;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

/**
 * Exports TLS keying material using the API that was added with Java 25.
 *
 * @see ExtendedSSLSession#exportKeyingMaterialData(String, byte[], int)
 */
public final class Java25TlsKeyingMaterialExporter implements TlsKeyingMaterialExporter {

    @Override
    public boolean isAvailable() {
        // This class can only be loaded by Java 25 or higher.
        return true;
    }

    @Override
    public byte[] exportKeyingMaterial(SSLSocket sslSocket, String label, byte[] context, int length) throws SSLException {
        return exportKeyingMaterial(sslSocket.getSession(), label, context, length);
    }

    @Override
    public byte[] exportKeyingMaterial(SSLEngine sslEngine, String label, byte[] context, int length) throws SSLException {
        return exportKeyingMaterial(sslEngine.getSession(), label, context, length);
    }

    private static byte[] exportKeyingMaterial(SSLSession sslSession, String label, byte[] context, int length)
                    throws SSLException {
        if (!(sslSession instanceof ExtendedSSLSession extendedSslSession)) {
            throw new SSLException("The TLS session does not support to export keying material: " + sslSession.getClass());
        }
        return extendedSslSession.exportKeyingMaterialData(label, context, length);
    }
}
