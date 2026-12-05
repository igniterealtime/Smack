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
package org.jivesoftware.smack.sm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class SMUtilsTest {

    private static final long MAX_HEIGHT = 0xFFFFFFFFL;

    @Test
    public void incrementHeightWrapsAround() {
        assertEquals(1, SMUtils.incrementHeight(0));
        assertEquals(MAX_HEIGHT, SMUtils.incrementHeight(MAX_HEIGHT - 1));
        assertEquals(0, SMUtils.incrementHeight(MAX_HEIGHT));
    }

    @Test
    public void calculateDelta() {
        assertEquals(0, SMUtils.calculateDelta(23, 23));
        assertEquals(19, SMUtils.calculateDelta(42, 23));
    }

    @Test
    public void calculateDeltaOfWrappedCounter() {
        assertEquals(1, SMUtils.calculateDelta(0, MAX_HEIGHT));
        assertEquals(5, SMUtils.calculateDelta(2, MAX_HEIGHT - 2));
    }

    @Test
    public void calculateDeltaOfLowerReportedCount() {
        // A lower reported count is indistinguishable from a wrapped counter. Hence the result is a delta which is
        // larger than the number of stanzas the caller is able to acknowledge.
        assertEquals(MAX_HEIGHT, SMUtils.calculateDelta(1, 2));
    }
}
