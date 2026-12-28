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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
public class AsyncButOrderedTest {

    /**
     * Keys are often equal, but not the same object. For example the JIDs of the received stanzas.
     */
    private static final class Key {
        private final int id;

        private Key(int id) {
            this.id = id;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key && ((Key) other).id == id;
        }

        @Override
        public int hashCode() {
            return id;
        }
    }

    /**
     * The runnables of a key must not get lost if the key object, which was used first, is garbage collected.
     *
     * @throws InterruptedException if the thread was interrupted.
     */
    @Test
    public void runnablesAreNotLostIfEqualKeyIsGarbageCollected() throws InterruptedException {
        Queue<Runnable> handlers = new ArrayDeque<>();
        AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(handlers::add);
        List<Integer> performed = new ArrayList<>();

        Key firstKey = new Key(1);
        WeakReference<Key> firstKeyReference = new WeakReference<>(firstKey);
        assertTrue(asyncButOrdered.performAsyncButOrdered(firstKey, () -> performed.add(1)));
        handlers.remove().run();

        assertTrue(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(2)));

        firstKey = null;
        while (firstKeyReference.get() != null) {
            System.gc();
            Thread.sleep(10);
        }

        // There is already a handler, which has yet to run.
        assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(3)));
        handlers.remove().run();

        assertEquals(Arrays.asList(1, 2, 3), performed);
        assertTrue(handlers.isEmpty());
    }

    @Test
    public void continuesAfterRunnableThrew() {
        Queue<Runnable> handlers = new ArrayDeque<>();
        AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(handlers::add);
        List<Integer> performed = new ArrayList<>();

        asyncButOrdered.performAsyncButOrdered(new Key(1), () -> {
            throw new IllegalStateException("Deliberately thrown by test");
        });
        asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(1));

        assertThrows(IllegalStateException.class, () -> handlers.remove().run());
        assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(2)));
        handlers.remove().run();

        assertEquals(Arrays.asList(1, 2), performed);
        assertTrue(handlers.isEmpty());
    }

    /**
     * If the executor rejects a handler, then the key must not be blocked for good.
     */
    @Test
    public void continuesAfterExecutorRejectedHandler() {
        Queue<Runnable> handlers = new ArrayDeque<>();
        AtomicBoolean reject = new AtomicBoolean(true);
        AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(handler -> {
            if (reject.get()) {
                throw new RejectedExecutionException("Deliberately thrown by test");
            }
            handlers.add(handler);
        });
        List<Integer> performed = new ArrayList<>();

        assertThrows(RejectedExecutionException.class,
                        () -> asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(1)));

        reject.set(false);
        assertTrue(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(2)));
        assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> {
            throw new IllegalStateException("Deliberately thrown by test");
        }));
        assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(3)));

        // Now the handler, which should continue after the runnable threw, is rejected.
        reject.set(true);
        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> handlers.remove().run());
        assertEquals(1, exception.getSuppressed().length);
        assertTrue(handlers.isEmpty());

        reject.set(false);
        assertTrue(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(4)));
        handlers.remove().run();

        assertEquals(Arrays.asList(1, 2, 3, 4), performed);
        assertTrue(handlers.isEmpty());
    }

    /**
     * Some executors keep the handler although they threw, for example because they could not start a thread. There must
     * nevertheless be only one active handler per key.
     */
    @Test
    public void onlyOneHandlerIsActiveIfExecutorThrowsButKeepsHandler() {
        Queue<Runnable> handlers = new ArrayDeque<>();
        AtomicBoolean throwException = new AtomicBoolean(true);
        AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(handler -> {
            handlers.add(handler);
            if (throwException.get()) {
                throw new IllegalStateException("Deliberately thrown by test");
            }
        });
        List<Integer> performed = new ArrayList<>();

        assertThrows(IllegalStateException.class,
                        () -> asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(1)));
        throwException.set(false);
        assertTrue(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> {
            // Another thread of the executor runs the first handler while this runnable is performed.
            assertEquals(1, handlers.size());
            handlers.remove().run();
            performed.add(2);
        }));
        assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(3)));
        Runnable keptHandler = handlers.remove();
        Runnable secondHandler = handlers.remove();
        handlers.add(keptHandler);
        secondHandler.run();
        assertEquals(Arrays.asList(1, 2, 3), performed);

        // If there is no other handler, then the one which was kept has to do the work.
        throwException.set(true);
        assertThrows(IllegalStateException.class,
                        () -> asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(4)));
        handlers.remove().run();
        assertEquals(Arrays.asList(1, 2, 3, 4), performed);
    }

    /**
     * An executor may run the handler in the calling thread, in which case it also throws the exceptions of the runnables.
     */
    @Test
    public void worksWithExecutorThatRunsInCallingThread() {
        AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(Runnable::run);
        List<Integer> performed = new ArrayList<>();

        assertThrows(IllegalStateException.class, () -> asyncButOrdered.performAsyncButOrdered(new Key(1), () -> {
            assertFalse(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(1)));
            throw new IllegalStateException("Deliberately thrown by test");
        }));
        assertTrue(asyncButOrdered.performAsyncButOrdered(new Key(1), () -> performed.add(2)));

        assertEquals(Arrays.asList(1, 2), performed);
    }

    @Test
    public void runnablesOfSameKeyAreNeitherLostNorReordered() throws InterruptedException {
        final int keys = 4;
        final int runnablesPerKey = 20 * 1000;

        List<List<Integer>> performed = new ArrayList<>();
        for (int i = 0; i < keys; i++) {
            // Those lists are deliberately not thread-safe, as the runnables of a key must not run concurrently.
            performed.add(new ArrayList<>());
        }

        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch latch = new CountDownLatch(keys * runnablesPerKey);
        ExecutorService executorService = Executors.newCachedThreadPool();
        try {
            AsyncButOrdered<Key> asyncButOrdered = new AsyncButOrdered<>(executorService);
            for (int i = 0; i < keys; i++) {
                final int id = i;
                executorService.execute(() -> {
                    try {
                        for (int j = 0; j < runnablesPerKey; j++) {
                            final int number = j;
                            asyncButOrdered.performAsyncButOrdered(new Key(id), () -> {
                                performed.get(id).add(number);
                                latch.countDown();
                            });
                        }
                    } catch (RuntimeException e) {
                        failures.add(e);
                    }
                });
            }
            assertTrue(latch.await(30, TimeUnit.SECONDS), latch.getCount() + " runnables got lost");
        } finally {
            executorService.shutdownNow();
        }

        assertEquals(Collections.emptyList(), failures);
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < runnablesPerKey; i++) {
            expected.add(i);
        }
        for (List<Integer> performedOfKey : performed) {
            assertEquals(expected, performedOfKey);
        }
    }
}
