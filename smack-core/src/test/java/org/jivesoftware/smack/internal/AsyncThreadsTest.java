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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;

import org.jivesoftware.smack.util.AsyncThreadFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

public class AsyncThreadsTest {

    private static final String CLASS_OF_NEWER_JAVA = "org.example.ClassOfNewerJava";

    @Test
    @DisabledIfSystemProperty(named = "smack.test.virtualThreads", matches = "true", disabledReason = "Requires that there is no factory")
    public void unstartedDaemonThreadPerDefault() {
        assertFalse(AsyncThreads.isFactoryAvailable());

        Thread thread = AsyncThreads.newThread(() -> { });
        assertEquals(Thread.State.NEW, thread.getState());
        assertTrue(thread.isDaemon());
    }

    @Test
    public void findsAvailableFactory() {
        assertInstanceOf(AvailableFactory.class, AsyncThreads.findFactory(classLoader(AvailableFactory.class.getName())));
    }

    @Test
    public void findsFactoryOfSecondClassLoader() {
        assertInstanceOf(AvailableFactory.class,
                        AsyncThreads.findFactory(classLoader(), classLoader(AvailableFactory.class.getName())));
    }

    /**
     * The factories can be in the class path of platforms they can not be used on.
     */
    @Test
    public void ignoresFactoriesOfOtherPlatforms() {
        ClassLoader classLoader = classLoader(CLASS_OF_NEWER_JAVA, "org.example.MissingClass",
                        UnavailableFactory.class.getName(), AvailableFactory.class.getName());
        assertThrows(UnsupportedClassVersionError.class, () -> classLoader.loadClass(CLASS_OF_NEWER_JAVA));
        assertInstanceOf(AvailableFactory.class, AsyncThreads.findFactory(classLoader));

        assertNull(AsyncThreads.findFactory(classLoader(CLASS_OF_NEWER_JAVA, "org.example.MissingClass",
                        UnavailableFactory.class.getName())));
    }

    @Test
    public void doesNotLoopIfServiceConfigurationCanNotBeRead() {
        assertNull(AsyncThreads.findFactory(new ClassLoader(getClass().getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                throw new IOException("Test");
            }
        }));
    }

    /**
     * Create a class loader with a service configuration that consists of the given factories.
     *
     * @param factories the names of the classes.
     * @return the class loader.
     */
    private static ClassLoader classLoader(String... factories) {
        final byte[] serviceConfiguration = String.join("\n", factories).getBytes(StandardCharsets.UTF_8);
        return new ClassLoader(AsyncThreadsTest.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (!name.equals("META-INF/services/" + AsyncThreadFactory.class.getName())) {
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

    public static class AvailableFactory implements AsyncThreadFactory {
        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public Thread newThread(Runnable runnable) {
            throw new UnsupportedOperationException();
        }
    }

    public static final class UnavailableFactory extends AvailableFactory {
        @Override
        public boolean isAvailable() {
            return false;
        }
    }
}
