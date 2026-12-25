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
package org.jivesoftware.smack.xml.stax;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

import org.jivesoftware.smack.xml.SmackXmlParser;

import org.junit.jupiter.api.Test;

public class SmackXmlParserClassLoaderTest {

    /**
     * The parser must be found if the first thread that uses Smack has a context class loader which can not see it.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void factoryIsFoundIndependentOfContextClassLoader() throws Exception {
        List<URL> urls = new ArrayList<>();
        for (String path : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(new File(path).toURI().toURL());
        }

        final Thread currentThread = Thread.currentThread();
        final ClassLoader contextClassLoader = currentThread.getContextClassLoader();
        // Load Smack with a class loader of its own, as another test may already have looked up the factory.
        try (URLClassLoader smackClassLoader = new URLClassLoader(urls.toArray(new URL[0]), null);
                        URLClassLoader emptyClassLoader = new URLClassLoader(new URL[0], null)) {
            currentThread.setContextClassLoader(emptyClassLoader);
            Object factory = smackClassLoader.loadClass(SmackXmlParser.class.getName())
                            .getMethod("getXmlPullParserFactory")
                            .invoke(null);
            assertEquals(StaxXmlPullParserFactory.class.getName(), factory.getClass().getName());
        } finally {
            currentThread.setContextClassLoader(contextClassLoader);
        }
    }
}
