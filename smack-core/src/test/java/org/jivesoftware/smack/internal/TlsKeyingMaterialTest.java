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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;

import org.jivesoftware.smack.util.tls.TlsKeyingMaterialExporter;

import org.junit.jupiter.api.Test;

public class TlsKeyingMaterialTest {

    private static final String CLASS_OF_NEWER_JAVA = "org.example.ClassOfNewerJava";

    @Test
    public void noExporterPerDefault() {
        assertFalse(TlsKeyingMaterial.isExporterAvailable());
        assertNull(TlsKeyingMaterial.export((SSLSocket) null, "label", new byte[0], 32));
        assertNull(TlsKeyingMaterial.export((SSLEngine) null, "label", new byte[0], 32));
    }

    @Test
    public void findsAvailableExporter() {
        assertInstanceOf(AvailableExporter.class,
                        TlsKeyingMaterial.findExporter(classLoader(AvailableExporter.class.getName())));
    }

    @Test
    public void findsExporterOfSecondClassLoader() {
        assertInstanceOf(AvailableExporter.class,
                        TlsKeyingMaterial.findExporter(classLoader(), classLoader(AvailableExporter.class.getName())));
    }

    /**
     * The exporters can be in the class path of platforms they can not be used on.
     */
    @Test
    public void ignoresExportersOfOtherPlatforms() {
        ClassLoader classLoader = classLoader(CLASS_OF_NEWER_JAVA, "org.example.MissingClass",
                        ExporterWithMissingClass.class.getName(), UnavailableExporter.class.getName(),
                        AvailableExporter.class.getName());
        assertThrows(UnsupportedClassVersionError.class, () -> classLoader.loadClass(CLASS_OF_NEWER_JAVA));
        assertInstanceOf(AvailableExporter.class, TlsKeyingMaterial.findExporter(classLoader));

        assertNull(TlsKeyingMaterial.findExporter(classLoader(CLASS_OF_NEWER_JAVA, "org.example.MissingClass",
                        ExporterWithMissingClass.class.getName(), UnavailableExporter.class.getName())));
    }

    @Test
    public void doesNotLoopIfServiceConfigurationCanNotBeRead() {
        assertNull(TlsKeyingMaterial.findExporter(new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                throw new IOException("Test");
            }
        }));
    }

    /**
     * Create a class loader with a service configuration that consists of the given exporters.
     *
     * @param exporters the names of the classes.
     * @return the class loader.
     */
    private static ClassLoader classLoader(String... exporters) {
        final byte[] serviceConfiguration = String.join("\n", exporters).getBytes(StandardCharsets.UTF_8);
        return new ClassLoader(TlsKeyingMaterialTest.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (!name.equals("META-INF/services/" + TlsKeyingMaterialExporter.class.getName())) {
                    return super.getResources(name);
                }
                URL url = new URL("test", null, 0, "/" + name, new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL url) {
                        return new URLConnection(url) {
                            @Override
                            public void connect() {
                            }

                            @Override
                            public InputStream getInputStream() {
                                return new ByteArrayInputStream(serviceConfiguration);
                            }
                        };
                    }
                });
                return Collections.enumeration(Collections.singleton(url));
            }

            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (!name.equals(CLASS_OF_NEWER_JAVA)) {
                    throw new ClassNotFoundException(name);
                }
                // The start of a class file: the magic number, followed by the minor and the major version.
                byte[] classFile = new byte[64];
                classFile[0] = (byte) 0xca;
                classFile[1] = (byte) 0xfe;
                classFile[2] = (byte) 0xba;
                classFile[3] = (byte) 0xbe;
                classFile[6] = 0x7f;
                return defineClass(name, classFile, 0, classFile.length);
            }
        };
    }

    public static class AvailableExporter implements TlsKeyingMaterialExporter {
        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public byte[] exportKeyingMaterial(SSLSocket sslSocket, String label, byte[] context, int length) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] exportKeyingMaterial(SSLEngine sslEngine, String label, byte[] context, int length) {
            throw new UnsupportedOperationException();
        }
    }

    public static final class UnavailableExporter extends AvailableExporter {
        @Override
        public boolean isAvailable() {
            return false;
        }
    }

    /**
     * Behaves like the exporter for Android if the platform is Java.
     */
    public static final class ExporterWithMissingClass extends AvailableExporter {
        @Override
        public boolean isAvailable() {
            throw new NoClassDefFoundError("android/os/Build$VERSION");
        }
    }
}
