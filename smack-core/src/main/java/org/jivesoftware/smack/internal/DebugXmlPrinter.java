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

import java.io.IOException;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jxmpp.xml.splitter.XmlPrettyPrinter;
import org.jxmpp.xml.splitter.XmppXmlSplitter;

/**
 * Pretty prints an XMPP stream for a debugger. A debugger must not affect the connection. Therefore, if the stream can
 * not be processed by the splitter, which only accepts a subset of XML, then the stream is passed on as it is.
 */
public final class DebugXmlPrinter {

    private static final Logger LOGGER = Logger.getLogger(DebugXmlPrinter.class.getName());

    private final Consumer<CharSequence> sink;
    private final XmppXmlSplitter splitter;

    private boolean splitterFailed;

    public DebugXmlPrinter(Consumer<CharSequence> sink) {
        this.sink = sink;
        XmlPrettyPrinter xmlPrettyPrinter = XmlPrettyPrinter.builder()
                        .setPrettyWriter(sb -> sink.accept(sb))
                        .build();
        splitter = new XmppXmlSplitter(xmlPrettyPrinter);
    }

    public void append(CharSequence xml) {
        if (!splitterFailed) {
            try {
                splitter.append(xml);
                return;
            } catch (IOException | RuntimeException e) {
                // The state of the splitter is undefined from now on, hence do not use it for the rest of the stream.
                splitterFailed = true;
                LOGGER.log(Level.WARNING, "Can not pretty print the XMPP stream, the debugger gets it as it is from now on", e);
            }
        }
        sink.accept(xml);
    }
}
