/*
 *
 * Copyright © 2015-2024 Florian Schmaus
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

import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * A lightweight implementation of a MultiMap, that is a Map that is able to hold multiple values for every key.
 * <p>
 * This MultiMap uses an array together with an {@link ArrayList} for each key in order to keep the order of its entries.
 * </p>
 *
 * @param <K> the type of the keys the map uses.
 * @param <V> the type of the values the map uses.
 */
public class MultiMap<K, V> {

    /**
     * The constant value {@value}.
     */
    public static final int DEFAULT_MAP_SIZE = 6;

    private static final int ENTRY_LIST_SIZE = 3;

    private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;
    private static final int MAX_KEY_COUNT = MAX_ARRAY_SIZE / 2;

    // Keys and their value lists are stored in adjacent slots.
    private Object[] entries;

    private int keyCount;
    private int modCount;

    private boolean unmodifiable;

    /**
     * Constructs a new MultiMap with a initial capacity of {@link #DEFAULT_MAP_SIZE}.
     */
    public MultiMap() {
        this(DEFAULT_MAP_SIZE);
    }

    /**
     * Constructs a new MultiMap.
     *
     * @param size the initial capacity.
     */
    public MultiMap(int size) {
        if (size < 0) {
            size = 0;
        }
        if (size > MAX_KEY_COUNT) {
            throw new OutOfMemoryError("Required array size too large");
        }
        entries = new Object[size << 1];
    }

    public int size() {
        int size = 0;
        for (int i = 0; i < keyCount; i++) {
            size += valuesAt(i).size();
        }
        return size;
    }

    public boolean isEmpty() {
        return keyCount == 0;
    }

    public boolean containsKey(K key) {
        return findKey(key) >= 0;
    }

    public boolean containsValue(V value) {
        for (int i = 0; i < keyCount; i++) {
            if (valuesAt(i).contains(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Get the first value for the given key, or <code>null</code> if there are no entries.
     *
     * @param key TODO javadoc me please
     * @return the first value or null.
     */
    public V getFirst(K key) {
        int index = findKey(key);
        if (index < 0) {
            return null;
        }
        List<V> values = valuesAt(index);
        return values.isEmpty() ? null : values.get(0);
    }

    /**
     * Get all values for the given key. Returns the empty set if there are none.
     * <p>
     * Changes to the returned set will update the underlying MultiMap if the return set is not empty.
     * </p>
     *
     * @param key TODO javadoc me please
     * @return all values for the given key.
     */
    public List<V> getAll(K key) {
        int index = findKey(key);
        return index < 0 ? Collections.emptyList() : valuesAt(index);
    }

    public boolean put(K key, V value) {
        return putInternal(key, value, false);
    }

    public boolean putFirst(K key, V value) {
        return putInternal(key, value, true);
    }

    private boolean putInternal(K key, V value, boolean first) {
        checkModifiable();
        int index = findKey(key);
        if (index >= 0) {
            List<V> values = valuesAt(index);
            if (first) {
                values.add(0, value);
            } else {
                values.add(value);
            }
            return true;
        }

        ensureCapacity(keyCount + 1);
        List<V> values = new ArrayList<>(ENTRY_LIST_SIZE);
        int offset = keyCount << 1;
        entries[offset] = key;
        entries[offset + 1] = values;
        keyCount++;
        modCount++;

        if (first) {
            values.add(0, value);
        } else {
            values.add(value);
        }

        return false;
    }

    /**
     * Removes all mappings for the given key and returns the first value if there where mappings or <code>null</code> if not.
     *
     * @param key TODO javadoc me please
     * @return the first value of the given key or null.
     */
    public V remove(K key) {
        checkModifiable();
        int index = findKey(key);
        if (index < 0) {
            return null;
        }
        List<V> values = valuesAt(index);
        removeKeyAt(index);
        if (values.isEmpty()) {
            return null;
        }
        return values.iterator().next();
    }

    /**
     * Remove the mapping of the given key to the value.
     * <p>
     * Returns <code>true</code> if the mapping was removed and <code>false</code> if the mapping did not exist.
     * </p>
     *
     * @param key TODO javadoc me please
     * @param value TODO javadoc me please
     * @return true if the mapping was removed, false otherwise.
     */
    public boolean removeOne(K key, V value) {
        int index = findKey(key);
        if (index < 0) {
            return false;
        }
        List<V> values = valuesAt(index);
        boolean res = values.remove(value);
        if (values.isEmpty()) {
            // Remove the key also if the value set is now empty
            removeKeyAt(index);
        }
        return res;
    }

    /**
     * Remove the given number of values for a given key. May return less values than requested.
     *
     * @param key the key to remove from.
     * @param num the number of values to remove.
     * @return a list of the removed values.
     * @since 4.4.0
     */
    @SuppressWarnings("MixedMutabilityReturnType")
    public List<V> remove(K key, int num) {
        int index = findKey(key);
        if (index < 0) {
            return Collections.emptyList();
        }

        List<V> values = valuesAt(index);
        final int resultSize = values.size() > num ? num : values.size();
        final List<V> result = new ArrayList<>(resultSize);
        for (int i = 0; i < resultSize; i++) {
            result.add(values.get(0));
        }

        if (values.isEmpty()) {
            removeKeyAt(index);
        }

        return result;
    }

    public void putAll(Map<? extends K, ? extends V> map) {
        for (Map.Entry<? extends K, ? extends V> entry : map.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    public void clear() {
        checkModifiable();
        Arrays.fill(entries, 0, keyCount << 1, null);
        keyCount = 0;
        modCount++;
    }

    public Set<K> keySet() {
        var keySet = new KeySet();
        if (!unmodifiable) {
            return keySet;
        }
        return Collections.unmodifiableSet(keySet);
    }

    /**
     * Returns a new list containing all values of this multi map.
     *
     * @return a new list with all values.
     */
    public List<V> values() {
        List<V> values = new ArrayList<>(size());
        for (int i = 0; i < keyCount; i++) {
            values.addAll(valuesAt(i));
        }
        return values;
    }

    public Set<Map.Entry<K, V>> entrySet() {
        Set<Map.Entry<K, V>> entrySet = new LinkedHashSet<>(size());
        for (int i = 0; i < keyCount; i++) {
            K key = keyAt(i);
            for (V value : valuesAt(i)) {
                entrySet.add(new SimpleMapEntry<>(key, value));
            }
        }
        return entrySet;
    }

    public MultiMap<K, V> asUnmodifiableMultiMap() {
        MultiMap<K, V> unmodifiableMultiMap = new MultiMap<>(keyCount);
        for (int i = 0; i < keyCount; i++) {
            int offset = i << 1;
            unmodifiableMultiMap.entries[offset] = keyAt(i);
            unmodifiableMultiMap.entries[offset + 1] = Collections.unmodifiableList(valuesAt(i));
        }
        unmodifiableMultiMap.keyCount = keyCount;
        unmodifiableMultiMap.unmodifiable = true;
        return unmodifiableMultiMap;
    }

    @Override
    public MultiMap<K, V> clone() {
        MultiMap<K, V> clone = new MultiMap<>(keyCount);
        for (int i = 0; i < keyCount; i++) {
            int offset = i << 1;
            clone.entries[offset] = keyAt(i);
            clone.entries[offset + 1] = CollectionUtil.newListWith(valuesAt(i));
        }
        clone.keyCount = keyCount;
        return clone;
    }

    private int findKey(Object key) {
        if (keyCount == 0) {
            return -1;
        }
        int lastIndex = keyCount - 1;
        if (Objects.equals(key, entries[lastIndex << 1])) {
            return lastIndex;
        }
        for (int i = 0; i < lastIndex; i++) {
            Object storedKey = entries[i << 1];
            if (Objects.equals(key, storedKey)) {
                return i;
            }
        }
        return -1;
    }

    @SuppressWarnings("unchecked")
    private K keyAt(int index) {
        return (K) entries[index << 1];
    }

    @SuppressWarnings("unchecked")
    private List<V> valuesAt(int index) {
        return (List<V>) entries[(index << 1) + 1];
    }

    private void ensureCapacity(int minKeyCapacity) {
        int currentCapacity = entries.length >> 1;
        if (currentCapacity >= minKeyCapacity) {
            return;
        }

        int newCapacity = currentCapacity + (currentCapacity >> 1) + 1;
        if (newCapacity < minKeyCapacity) {
            newCapacity = minKeyCapacity;
        }
        if (newCapacity > MAX_KEY_COUNT) {
            if (minKeyCapacity > MAX_KEY_COUNT) {
                throw new OutOfMemoryError("Required array size too large");
            }
            newCapacity = MAX_KEY_COUNT;
        }
        entries = Arrays.copyOf(entries, newCapacity << 1);
    }

    private void removeKeyAt(int index) {
        checkModifiable();
        int numKeysToMove = keyCount - index - 1;
        if (numKeysToMove > 0) {
            System.arraycopy(entries, (index + 1) << 1, entries, index << 1, numKeysToMove << 1);
        }
        keyCount--;
        entries[keyCount << 1] = null;
        entries[(keyCount << 1) + 1] = null;
        modCount++;
    }

    private void checkModifiable() {
        if (unmodifiable) {
            throw new UnsupportedOperationException();
        }
    }

    private final class KeySet extends AbstractSet<K> {
        @Override
        public int size() {
            return keyCount;
        }

        @Override
        public boolean contains(Object key) {
            return findKey(key) >= 0;
        }

        @Override
        public Iterator<K> iterator() {
            return new KeyIterator();
        }

        @Override
        public boolean remove(Object key) {
            checkModifiable();
            int index = findKey(key);
            if (index < 0) {
                return false;
            }
            removeKeyAt(index);
            return true;
        }

        @Override
        public void clear() {
            MultiMap.this.clear();
        }
    }

    private final class KeyIterator implements Iterator<K> {
        private int nextIndex;
        private int lastIndex = -1;
        private int expectedModCount = modCount;

        @Override
        public boolean hasNext() {
            return nextIndex < keyCount;
        }

        @Override
        public K next() {
            checkForComodification();
            if (nextIndex >= keyCount) {
                throw new NoSuchElementException();
            }
            lastIndex = nextIndex++;
            return keyAt(lastIndex);
        }

        @Override
        public void remove() {
            checkForComodification();
            if (lastIndex < 0) {
                throw new IllegalStateException();
            }
            checkModifiable();
            removeKeyAt(lastIndex);
            nextIndex = lastIndex;
            lastIndex = -1;
            expectedModCount = modCount;
        }

        private void checkForComodification() {
            if (modCount != expectedModCount) {
                throw new ConcurrentModificationException();
            }
        }
    }

    private static final class SimpleMapEntry<K, V> implements Map.Entry<K, V> {
        private final K key;
        private V value;

        private SimpleMapEntry(K key, V value) {
            this.key = key;
            this.value = value;
        }

        @Override
        public K getKey() {
            return key;
        }

        @Override
        public V getValue() {
            return value;
        }

        @Override
        public V setValue(V value) {
            V tmp = this.value;
            this.value = value;
            return tmp;
        }
    }

}
