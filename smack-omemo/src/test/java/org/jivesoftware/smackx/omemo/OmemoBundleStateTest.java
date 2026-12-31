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
package org.jivesoftware.smackx.omemo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.jivesoftware.smackx.omemo.trust.OmemoFingerprint;

import org.junit.jupiter.api.Test;

public class OmemoBundleStateTest {

    private static final long INTERVAL = OmemoBundleState.PUBLICATION_INTERVAL_MILLIS;

    private static final OmemoFingerprint IDENTITY_KEY = new OmemoFingerprint("FINGER");

    private final OmemoBundleState state = new OmemoBundleState();

    @Test
    public void publishedKeysAreCompared() {
        Set<Integer> preKeys = new HashSet<>(Arrays.asList(1, 2));
        assertFalse(state.isPublished(IDENTITY_KEY, preKeys, 1));

        state.setPublished(IDENTITY_KEY, preKeys, 1);
        assertTrue(state.isPublished(IDENTITY_KEY, new HashSet<>(preKeys), 1));
        assertFalse(state.isPublished(new OmemoFingerprint("TOE"), preKeys, 1));
        assertFalse(state.isPublished(IDENTITY_KEY, Collections.singleton(1), 1));
        assertFalse(state.isPublished(IDENTITY_KEY, preKeys, 2));
    }

    @Test
    public void firstPublicationIsNotDelayed() {
        assertEquals(0, state.getDelayMillis(1000));
        state.setPublished(IDENTITY_KEY, Collections.singleton(1), 1);
        assertEquals(0, state.getDelayMillis(1000));
    }

    @Test
    public void nextPublicationIsDelayed() {
        state.beginAttempt(1000);
        state.setPublished(IDENTITY_KEY, Collections.singleton(1), 1);

        assertEquals(INTERVAL, state.getDelayMillis(1000));
        assertEquals(INTERVAL - 1, state.getDelayMillis(1001));
        assertEquals(0, state.getDelayMillis(1000 + INTERVAL));
        assertEquals(0, state.getDelayMillis(1000 + 2 * INTERVAL));
        assertEquals(INTERVAL, state.getDelayMillis(0));
    }

    @Test
    public void delayIncreasesAfterFailures() {
        long[] expectedFactors = { 1, 2, 4, 8, 16, 32, 64, 64 };
        for (long factor : expectedFactors) {
            state.beginAttempt(1000);
            assertEquals(factor * INTERVAL, state.getDelayMillis(1000));
        }

        state.beginAttempt(1000);
        state.setPublished(IDENTITY_KEY, Collections.singleton(1), 1);
        assertEquals(INTERVAL, state.getDelayMillis(1000));
    }

    @Test
    public void onlyLastScheduledPublicationIsCarriedOut() {
        assertFalse(state.isPublicationScheduled());

        long first = state.schedulePublication();
        assertTrue(state.isPublicationScheduled(first));
        long second = state.schedulePublication();
        assertFalse(state.isPublicationScheduled(first));
        assertTrue(state.isPublicationScheduled(second));

        // Somebody else published it in the meantime.
        state.setPublished(IDENTITY_KEY, Collections.singleton(1), 1);
        assertFalse(state.isPublicationScheduled());
        long third = state.schedulePublication();
        assertFalse(state.isPublicationScheduled(second));
        assertTrue(state.isPublicationScheduled(third));
    }

    @Test
    public void purgeAppliesUntilNextPublication() {
        state.schedulePublication();
        state.setPurged();
        assertTrue(state.isPurged());
        assertFalse(state.isPublicationScheduled());

        state.setPublished(IDENTITY_KEY, Collections.singleton(1), 1);
        assertFalse(state.isPurged());
    }
}
