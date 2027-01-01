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
package org.jivesoftware.smack.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

public class MultiMapTest {

    @Test
    public void putAndOrderingTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();

        assertFalse(multiMap.put("first", "one"));
        assertTrue(multiMap.put("first", "two"));
        assertTrue(multiMap.putFirst("first", "zero"));
        assertFalse(multiMap.put(null, null));

        assertEquals(Arrays.asList("zero", "one", "two"), multiMap.getAll("first"));
        assertEquals(Arrays.asList("first", null), new ArrayList<>(multiMap.keySet()));
        assertNull(multiMap.getFirst(null));
        assertTrue(multiMap.containsValue(null));
        assertEquals(4, multiMap.size());
    }

    @Test
    public void getAllReturnsLiveMutableListForExistingKeyTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("key", "first");

        List<String> values = multiMap.getAll("key");
        multiMap.put("key", "second");
        values.add("third");

        assertEquals(Arrays.asList("first", "second", "third"), multiMap.getAll("key"));
        assertThrows(UnsupportedOperationException.class, () -> multiMap.getAll("missing").add("value"));

        multiMap.clear();
        multiMap.put("key", "new");
        assertEquals(Arrays.asList("first", "second", "third"), values);
        assertEquals(Arrays.asList("new"), multiMap.getAll("key"));
    }

    @Test
    public void externallyEmptyValuesKeepTheirKeyTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("key", "value");

        multiMap.getAll("key").clear();

        assertTrue(multiMap.containsKey("key"));
        assertFalse(multiMap.isEmpty());
        assertEquals(0, multiMap.size());
    }

    @Test
    public void removeOperationsTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("key", "first");
        multiMap.put("key", "second");
        multiMap.put("key", "first");

        assertFalse(multiMap.removeOne("key", "missing"));
        assertTrue(multiMap.removeOne("key", "first"));
        assertEquals(Arrays.asList("second", "first"), multiMap.getAll("key"));
        assertEquals("second", multiMap.remove("key"));
        assertFalse(multiMap.containsKey("key"));
        assertNull(multiMap.remove("missing"));
    }

    @Test
    public void removeValueTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("key", "first");
        var values = multiMap.getAll("key");
        values.remove("first");
        // getAll() will return an empty list
        assertTrue(multiMap.getAll("key").isEmpty());
        // remove() will return a null for the empty values
        assertNull(multiMap.remove("key"));
    }

    @Test
    public void keySetIsLiveMutableAndFailFastTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        Set<String> keys = multiMap.keySet();
        multiMap.put("first", "value");
        multiMap.put("second", "value");

        Iterator<String> iterator = keys.iterator();
        assertEquals("first", iterator.next());
        iterator.remove();
        assertFalse(multiMap.containsKey("first"));
        assertTrue(keys.remove("second"));
        assertTrue(keys.isEmpty());

        multiMap.put("third", "value");
        Iterator<String> failFastIterator = keys.iterator();
        assertEquals("third", failFastIterator.next());
        multiMap.put("fourth", "value");
        assertThrows(ConcurrentModificationException.class, failFastIterator::next);
    }

    @Test
    public void arrayGrowthPreservesKeyAndValueOrderTest() {
        MultiMap<Integer, Integer> multiMap = new MultiMap<>(0);
        for (int i = 0; i < 32; i++) {
            multiMap.put(i, i);
            multiMap.put(i, -i);
        }

        assertEquals(64, multiMap.size());
        for (int i = 0; i < 32; i++) {
            assertEquals(Arrays.asList(i, -i), multiMap.getAll(i));
        }
        assertEquals(32, multiMap.keySet().size());
        assertEquals(Integer.valueOf(0), new ArrayList<>(multiMap.keySet()).get(0));
        assertEquals(Integer.valueOf(31), new ArrayList<>(multiMap.keySet()).get(31));
    }

    @Test
    public void flattenedValuesAndEntrySetPreserveOrderTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("first", "one");
        multiMap.put("first", "two");
        multiMap.put("second", "three");

        assertEquals(Arrays.asList("one", "two", "three"), multiMap.values());

        List<String> entries = new ArrayList<>();
        for (Map.Entry<String, String> entry : multiMap.entrySet()) {
            entries.add(entry.getKey() + ":" + entry.getValue());
        }
        assertEquals(Arrays.asList("first:one", "first:two", "second:three"), entries);
    }

    @Test
    public void cloneHasIndependentKeysAndValueListsTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("first", "one");
        multiMap.put("second", "two");

        MultiMap<String, String> clone = multiMap.clone();
        assertNotSame(multiMap.getAll("first"), clone.getAll("first"));
        clone.getAll("first").add("clone-only");
        clone.remove("second");
        clone.put("third", "three");

        assertEquals(Arrays.asList("one"), multiMap.getAll("first"));
        assertEquals(Arrays.asList("first", "second"), new ArrayList<>(multiMap.keySet()));
        assertEquals(Arrays.asList("one", "clone-only"), clone.getAll("first"));
    }

    @Test
    public void unmodifiableMultiMapIsMembershipSnapshotWithLiveValueListsTest() {
        MultiMap<String, String> multiMap = new MultiMap<>();
        multiMap.put("key", "first");

        MultiMap<String, String> unmodifiable = multiMap.asUnmodifiableMultiMap();
        multiMap.put("key", "second");
        multiMap.put("later", "value");

        assertEquals(Arrays.asList("key"), new ArrayList<>(unmodifiable.keySet()));
        assertEquals(Arrays.asList("first", "second"), unmodifiable.getAll("key"));
        assertThrows(UnsupportedOperationException.class, () -> unmodifiable.put("new", "value"));
        assertThrows(UnsupportedOperationException.class, () -> unmodifiable.keySet().remove("key"));
        assertThrows(UnsupportedOperationException.class, () -> unmodifiable.getAll("key").add("third"));

        multiMap.remove("key");
        assertEquals(Arrays.asList("first", "second"), unmodifiable.getAll("key"));
    }
}
