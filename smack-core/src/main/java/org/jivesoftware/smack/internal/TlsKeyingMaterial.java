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
package org.jivesoftware.smack.internal;

import java.util.Iterator;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

/**
 * Provides access to the {@link TlsKeyingMaterialExporter} found via the Service Provider Interface (SPI).
 */
public final class TlsKeyingMaterial {

    private static final Logger LOGGER = Logger.getLogger(TlsKeyingMaterial.class.getName());

    /**
     * Limits how many failures to load an exporter are tolerated, as nothing guarantees that the iterator of the service
     * loader makes progress if it fails.
     */
    private static final int MAX_LOAD_FAILURES = 16;

    private static final TlsKeyingMaterialExporter EXPORTER = findExporter(
                    // Like in SmackXmlParser, the class loader of Smack is tried first, as the context class loader
                    // depends on the thread which happens to be the first one to use Smack.
                    TlsKeyingMaterial.class.getClassLoader(),
                    Thread.currentThread().getContextClassLoader());

    private TlsKeyingMaterial() {
    }

    /**
     * Check if there is an exporter that can be used on the current platform.
     *
     * @return <code>true</code> if there is an exporter.
     */
    public static boolean isExporterAvailable() {
        return EXPORTER != null;
    }

    /**
     * Export keying material of the TLS connection of the given socket.
     *
     * @param sslSocket the socket, whose handshake is completed.
     * @param label the label.
     * @param context the context, which may be empty.
     * @param length the number of bytes to export.
     * @return the exported keying material, or <code>null</code> if it can not be exported.
     */
    public static byte[] export(SSLSocket sslSocket, String label, byte[] context, int length) {
        return export(exporter -> exporter.exportKeyingMaterial(sslSocket, label, context, length));
    }

    /**
     * Export keying material of the TLS connection of the given engine.
     *
     * @param sslEngine the engine, whose handshake is completed.
     * @param label the label.
     * @param context the context, which may be empty.
     * @param length the number of bytes to export.
     * @return the exported keying material, or <code>null</code> if it can not be exported.
     */
    public static byte[] export(SSLEngine sslEngine, String label, byte[] context, int length) {
        return export(exporter -> exporter.exportKeyingMaterial(sslEngine, label, context, length));
    }

    private interface ExportFunction {
        byte[] export(TlsKeyingMaterialExporter exporter) throws SSLException;
    }

    private static byte[] export(ExportFunction exportFunction) {
        if (EXPORTER == null) {
            return null;
        }

        try {
            return exportFunction.export(EXPORTER);
        } catch (SSLException | RuntimeException e) {
            // For example an UnsupportedOperationException, if the application uses a different TLS implementation than
            // the one of the platform.
            LOGGER.log(Level.WARNING, "Could not export TLS keying material using " + EXPORTER, e);
            return null;
        }
    }

    static TlsKeyingMaterialExporter findExporter(ClassLoader... classLoaders) {
        for (ClassLoader classLoader : classLoaders) {
            Iterator<TlsKeyingMaterialExporter> iterator = ServiceLoader.load(TlsKeyingMaterialExporter.class,
                            classLoader).iterator();
            int failures = 0;
            while (failures < MAX_LOAD_FAILURES) {
                try {
                    if (!iterator.hasNext()) {
                        break;
                    }
                    TlsKeyingMaterialExporter exporter = iterator.next();
                    if (exporter.isAvailable()) {
                        return exporter;
                    }
                } catch (ServiceConfigurationError | LinkageError e) {
                    // This is expected if the exporter requires a newer platform than the current one, for example if
                    // smack-java25 is in the class path of Java 21.
                    failures++;
                    LOGGER.log(Level.FINE, "Ignoring TLS keying material exporter that can not be loaded", e);
                }
            }
        }
        return null;
    }
}
