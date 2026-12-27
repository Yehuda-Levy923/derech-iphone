package com.derech.app;

import java.util.Arrays;

/** A growable list of ints without boxing. */
final class IntList {
    int[] items;
    int size;

    IntList(int capacity) {
        items = new int[Math.max(8, capacity)];
    }

    void add(int item) {
        if (size == items.length) {
            items = Arrays.copyOf(items, size * 2);
        }
        items[size++] = item;
    }

    int[] trim() {
        return Arrays.copyOf(items, size);
    }
}
