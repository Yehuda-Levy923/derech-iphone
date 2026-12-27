package com.derech.app;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class LongIntMapTest {
    @Test
    public void growsPastItsExpectedSize() {
        LongIntMap map = new LongIntMap(4);
        for (int i = 1; i <= 10000; i++) {
            map.put(i * 0x100000001L, i);
        }
        map.put(0x100000001L, -7);

        assertEquals(-7, map.get(0x100000001L));
        for (int i = 2; i <= 10000; i++) {
            assertEquals(i, map.get(i * 0x100000001L));
        }
        assertEquals(-1, map.get(5));
    }
}
