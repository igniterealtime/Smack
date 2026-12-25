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
package org.jivesoftware.smack.debugger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;

import org.jivesoftware.smack.packet.TopLevelStreamElement;
import org.jivesoftware.smack.test.util.SmackTestSuite;

import org.junit.jupiter.api.Test;
import org.jxmpp.jid.EntityFullJid;

/**
 * A debugger must not affect the connection, not even if the stream contains what the splitter used for the pretty
 * printing does not support.
 */
public class SmackDebuggerTest extends SmackTestSuite {

    private static final String COMMENT = "<message><!-- comment --></message>";
    private static final String MESSAGE = "<message id='after-comment'/>";

    private final StringBuilder incoming = new StringBuilder();
    private final StringBuilder outgoing = new StringBuilder();

    private final SmackDebugger debugger = new SmackDebugger(null) {
        @Override
        public void userHasLogged(EntityFullJid user) {
        }

        @Override
        public void outgoingStreamSink(CharSequence outgoingCharSequence) {
            outgoing.append(outgoingCharSequence);
        }

        @Override
        public void incomingStreamSink(CharSequence incomingCharSequence) {
            incoming.append(incomingCharSequence);
        }

        @Override
        public void onIncomingStreamElement(TopLevelStreamElement streamElement) {
        }

        @Override
        public void onOutgoingStreamElement(TopLevelStreamElement streamElement) {
        }
    };

    @Test
    public void readerIsNotAffected() throws Exception {
        Reader reader = debugger.newConnectionReader(new StringReader(COMMENT + MESSAGE));
        StringBuilder read = new StringBuilder();
        char[] buffer = new char[COMMENT.length()];
        for (int length; (length = reader.read(buffer, 0, buffer.length)) >= 0;) {
            read.append(buffer, 0, length);
        }

        assertEquals(COMMENT + MESSAGE, read.toString());
        assertTrue(incoming.toString().endsWith(COMMENT + MESSAGE), incoming.toString());
    }

    @Test
    public void writerIsNotAffected() throws Exception {
        StringWriter stringWriter = new StringWriter();
        Writer writer = debugger.newConnectionWriter(stringWriter);
        // The debugger is only notified once the writer is flushed.
        writer.write(COMMENT);
        writer.flush();
        writer.write(MESSAGE);
        writer.flush();

        assertEquals(COMMENT + MESSAGE, stringWriter.toString());
        assertTrue(outgoing.toString().endsWith(COMMENT + MESSAGE), outgoing.toString());
    }
}
