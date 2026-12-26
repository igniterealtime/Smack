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
package org.jivesoftware.smack.android31;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

import android.net.ssl.SSLEngines;
import android.net.ssl.SSLSockets;
import android.os.Build;

/**
 * Exports TLS keying material using the API that was added with Android 12 (API level 31). It is not available on older
 * versions of Android, where Smack then behaves as if there is no exporter.
 *
 * @see SSLSockets#exportKeyingMaterial(SSLSocket, String, byte[], int)
 * @see SSLEngines#exportKeyingMaterial(SSLEngine, String, byte[], int)
 */
public final class Android31TlsKeyingMaterialExporter implements TlsKeyingMaterialExporter {

    @Override
    public boolean isAvailable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    @Override
    public byte[] exportKeyingMaterial(SSLSocket sslSocket, String label, byte[] context, int length) throws SSLException {
        return SSLSockets.exportKeyingMaterial(sslSocket, label, context, length);
    }

    @Override
    public byte[] exportKeyingMaterial(SSLEngine sslEngine, String label, byte[] context, int length) throws SSLException {
        return SSLEngines.exportKeyingMaterial(sslEngine, label, context, length);
    }
}
