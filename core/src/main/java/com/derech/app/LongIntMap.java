package com.derech.app;

/** A hash map from long to int without boxing. Keys must not be 0, and missing keys return -1. */
final class LongIntMap {
    private long[] keys;
    private int[] values;
    int size;

    LongIntMap(int expected) {
        int n = 16;
        while (n < expected * 2) {
            n <<= 1;
        }
        keys = new long[n];
        values = new int[n];
    }

    private static int mix(long key) {
        key ^= key >>> 33;
        key *= 0xff51afd7ed558ccdL;
        key ^= key >>> 33;
        return (int) key;
    }

    int get(long key) {
        if (key == 0) {
            return -1;
        }
        int mask = keys.length - 1;
        int slot = mix(key) & mask;
        while (keys[slot] != 0) {
            if (keys[slot] == key) {
                return values[slot];
            }
            slot = (slot + 1) & mask;
        }
        return -1;
    }

    void put(long key, int value) {
        if (key == 0) {
            return;
        }
        if (size * 2 >= keys.length) {
            rehash();
        }
        int mask = keys.length - 1;
        int slot = mix(key) & mask;
        while (keys[slot] != 0) {
            if (keys[slot] == key) {
                values[slot] = value;
                return;
            }
            slot = (slot + 1) & mask;
        }
        keys[slot] = key;
        values[slot] = value;
        size++;
    }

    private void rehash() {
        long[] ok = keys;
        int[] oldValues = values;
        keys = new long[ok.length * 2];
        values = new int[ok.length * 2];
        size = 0;
        for (int i = 0; i < ok.length; i++) {
            if (ok[i] != 0) {
                put(ok[i], oldValues[i]);
            }
        }
    }
}
