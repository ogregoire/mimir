package be.imgn.mimir.storage;

import java.util.Arrays;

/**
 * An open-addressing map from non-negative {@code long} keys to non-negative {@code int} values, without boxing. Not
 * thread-safe.
 */
final class LongIntMap {

    static final int ABSENT = -1;

    private static final long EMPTY = -1L;
    private static final long HASH_MULTIPLIER = 0x9E3779B97F4A7C15L;
    private static final int INITIAL_CAPACITY = 16;

    private long[] keys = newKeys(INITIAL_CAPACITY);
    private int[] values = new int[INITIAL_CAPACITY];
    private int size;

    int get(long key) {
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (keys[i] != EMPTY) {
            if (keys[i] == key) {
                return values[i];
            }
            i = (i + 1) & mask;
        }
        return ABSENT;
    }

    void put(long key, int value) {
        if ((size + 1) * 2 > keys.length) {
            grow();
        }
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (keys[i] != EMPTY && keys[i] != key) {
            i = (i + 1) & mask;
        }
        if (keys[i] == EMPTY) {
            size++;
        }
        keys[i] = key;
        values[i] = value;
    }

    void remove(long key) {
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (keys[i] != key) {
            if (keys[i] == EMPTY) {
                return;
            }
            i = (i + 1) & mask;
        }
        size--;
        int hole = i;
        int next = (i + 1) & mask;
        while (keys[next] != EMPTY) {
            int home = slot(keys[next], mask);
            if (((next - home) & mask) >= ((next - hole) & mask)) {
                keys[hole] = keys[next];
                values[hole] = values[next];
                hole = next;
            }
            next = (next + 1) & mask;
        }
        keys[hole] = EMPTY;
    }

    int size() {
        return size;
    }

    private void grow() {
        long[] oldKeys = keys;
        int[] oldValues = values;
        keys = newKeys(oldKeys.length * 2);
        values = new int[oldKeys.length * 2];
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != EMPTY) {
                put(oldKeys[i], oldValues[i]);
            }
        }
    }

    private static long[] newKeys(int capacity) {
        long[] keys = new long[capacity];
        Arrays.fill(keys, EMPTY);
        return keys;
    }

    private static int slot(long key, int mask) {
        return (int) ((key * HASH_MULTIPLIER) >>> Integer.SIZE) & mask;
    }
}
