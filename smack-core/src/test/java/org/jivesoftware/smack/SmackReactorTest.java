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
package org.jivesoftware.smack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.channels.Pipe;
import java.nio.channels.SelectionKey;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

public class SmackReactorTest {

    /**
     * An error which is thrown by a channel selected callback must not terminate the reactor thread which performed
     * the callback, as the reactor threads also serve the other channels.
     *
     * @throws Exception if an exception occurs.
     */
    @Test
    public void errorThrownByChannelSelectedCallbackDoesNotTerminateReactorThread() throws Exception {
        // More callbacks than the reactor has threads, so that no thread was left if an error terminated its thread.
        final int throwingCallbacks = 4;

        // Use a reactor of our own, and not the one which is shared by all connections.
        SmackReactor reactor = new SmackReactor("SmackReactorTest");
        Pipe pipe = Pipe.open();
        try {
            pipe.source().configureBlocking(false);

            AtomicInteger callbackCount = new AtomicInteger();
            BlockingQueue<Integer> performedCallbacks = new LinkedBlockingQueue<>();
            SelectionKey selectionKey = reactor.registerWithSelector(pipe.source(), SelectionKey.OP_READ,
                            (channel, key) -> {
                                int callback = callbackCount.incrementAndGet();
                                performedCallbacks.add(callback);
                                if (callback <= throwingCallbacks) {
                                    throw new AssertionError("Deliberately thrown by test");
                                }
                            });

            // The callbacks do not read this byte, hence the channel is selected whenever its selection key has the
            // read interest.
            pipe.sink().write(ByteBuffer.wrap(new byte[] { 1 }));

            for (int expectedCallback = 1; expectedCallback <= throwingCallbacks + 1; expectedCallback++) {
                Integer callback = performedCallbacks.poll(30, TimeUnit.SECONDS);
                assertEquals(expectedCallback, callback, "The reactor did not perform the callback");

                // The reactor cleared the interest ops of the selection key before it performed the callback.
                reactor.setInterestOps(selectionKey, SelectionKey.OP_READ);
            }
        } finally {
            pipe.sink().close();
            pipe.source().close();
        }
    }
}
