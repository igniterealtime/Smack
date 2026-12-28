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
package org.jivesoftware.smack.compression.zlib;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.Deflater;

import org.jivesoftware.smack.XmppInputOutputFilter;
import org.jivesoftware.smack.XmppInputOutputFilter.OutputResult;
import org.jivesoftware.smack.compression.XMPPInputOutputStream;
import org.jivesoftware.smack.compression.XMPPInputOutputStream.FlushMethod;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

public class ZlibXmppCompressionFactoryTest {

    private static final String PING = "<iq id='1' type='get'><ping xmlns='urn:xmpp:ping'/></iq>";

    private final XmppInputOutputFilter filter = fabricate();

    /**
     * The filter of the other entity.
     */
    private final XmppInputOutputFilter peer = fabricate();

    private static XmppInputOutputFilter fabricate() {
        return ZlibXmppCompressionFactory.INSTANCE.fabricate(null);
    }

    private static ByteBuffer buffer(String string, boolean direct) {
        byte[] bytes = string.getBytes(StandardCharsets.UTF_8);
        if (!direct) {
            return ByteBuffer.wrap(bytes);
        }
        ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
        buffer.put(bytes);
        ((java.nio.Buffer) buffer).flip();
        return buffer;
    }

    private String decompressedByPeer(OutputResult outputResult) throws IOException {
        ByteBuffer compressed = outputResult.filteredOutputData;
        ((java.nio.Buffer) compressed).flip();
        return toString(peer.input(compressed));
    }

    private static String toString(ByteBuffer decompressed) {
        if (decompressed == null) {
            return "";
        }
        ((java.nio.Buffer) decompressed).flip();
        return StandardCharsets.UTF_8.decode(decompressed).toString();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void heldBackDataIsFlushedWithoutFurtherData(boolean direct) throws IOException {
        // More data was announced, but there is none in the end.
        String decompressed = decompressedByPeer(filter.output(buffer(PING, direct), true, false, true));
        decompressed += decompressedByPeer(filter.output(null, true, false, false));

        assertEquals(PING, decompressed);

        // Everything was flushed.
        assertSame(OutputResult.NO_OUTPUT, filter.output(null, true, false, false));

        // The stream is still intact.
        assertEquals(PING, decompressedByPeer(filter.output(buffer(PING, direct), true, false, false)));
    }

    @Test
    public void heldBackDataIsNotFlushedIfMoreDataIsAnnounced() throws IOException {
        String decompressed = decompressedByPeer(filter.output(buffer(PING, false), true, false, true));
        assertSame(OutputResult.NO_OUTPUT, filter.output(null, true, false, true));
        decompressed += decompressedByPeer(filter.output(buffer(PING, false), true, false, false));

        assertEquals(PING + PING, decompressed);
    }

    @Test
    public void noOutputWithoutData() throws IOException {
        assertSame(OutputResult.NO_OUTPUT, filter.output(null, true, false, false));
    }

    @ParameterizedTest
    @EnumSource(FlushMethod.class)
    public void changedDestinationAddressWithoutData(FlushMethod flushMethod) throws IOException {
        final FlushMethod previousFlushMethod = XMPPInputOutputStream.getFlushMethod();
        XMPPInputOutputStream.setFlushMethod(flushMethod);
        try {
            String decompressed = decompressedByPeer(filter.output(buffer(PING, false), true, false, true));
            decompressed += decompressedByPeer(filter.output(null, true, true, false));
            assertEquals(PING, decompressed);
        } finally {
            XMPPInputOutputStream.setFlushMethod(previousFlushMethod);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    public void positionOfBuffersIsRespected(boolean direct) throws IOException {
        ByteBuffer outputData = buffer("skipped" + PING, direct);
        ((java.nio.Buffer) outputData).position("skipped".length());
        ByteBuffer compressed = filter.output(outputData, true, false, false).filteredOutputData;
        assertFalse(outputData.hasRemaining());
        ((java.nio.Buffer) compressed).flip();

        ByteBuffer inputData = direct ? ByteBuffer.allocateDirect(compressed.remaining() + 3)
                        : ByteBuffer.allocate(compressed.remaining() + 3);
        inputData.put(new byte[] { 1, 2, 3 });
        inputData.put(compressed);
        ((java.nio.Buffer) inputData).flip();
        ((java.nio.Buffer) inputData).position(3);

        assertEquals(PING, toString(peer.input(inputData)));
        assertFalse(inputData.hasRemaining());
    }

    @Test
    public void presetDictionaryIsRejected() {
        Deflater deflater = new Deflater();
        deflater.setDictionary("<message/>".getBytes(StandardCharsets.UTF_8));
        byte[] compressed = finish(deflater);

        assertThrows(IOException.class, () -> peer.input(ByteBuffer.wrap(compressed)));
    }

    @Test
    public void dataAfterEndOfCompressedDataIsRejected() throws IOException {
        byte[] compressed = finish(new Deflater());

        assertEquals(PING, toString(peer.input(ByteBuffer.wrap(compressed))));
        assertNull(peer.input(ByteBuffer.allocate(0)));
        assertThrows(IOException.class, () -> peer.input(ByteBuffer.wrap(new byte[] { 42 })));

        byte[] compressedAndMore = Arrays.copyOf(compressed, compressed.length + 1);
        assertThrows(IOException.class, () -> fabricate().input(ByteBuffer.wrap(compressedAndMore)));
    }

    private static byte[] finish(Deflater deflater) {
        deflater.setInput(PING.getBytes(StandardCharsets.UTF_8));
        deflater.finish();
        byte[] buffer = new byte[1024];
        int length = deflater.deflate(buffer);
        deflater.end();
        return Arrays.copyOf(buffer, length);
    }
}
