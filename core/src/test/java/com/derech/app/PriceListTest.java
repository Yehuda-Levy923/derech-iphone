package com.derech.app;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import org.junit.Test;

public class PriceListTest {
    @Test
    public void survivesSavingAndLoading() throws IOException {
        TestFeed feed = new TestFeed().prices().fareRule(213, "", "2", "6").fareRule(202, "5", "", "");

        PriceList list = PriceList.load(feed.priceList().save());

        assertEquals(2700, (int) list.stations.get(PriceList.pair(2, 6)));
        assertEquals(1450, (int) list.lines.get(5));
        assertEquals(8732, list.bus[4]);
    }
}
