package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

public class NamesTest {
    @Test
    public void searchIgnoresCasePunctuationAndFinalLetters() {
        assertEquals("tel aviv", Names.normalize("Tel-Aviv!"));
        assertEquals(Names.normalize("ירושלימ"), Names.normalize("ירושלים"));
        assertEquals("ביס", Names.normalize("בי\"ס"));
    }

    @Test
    public void spellingsThatSoundAlikeMatch() {
        assertEquals(Names.soundOf("rehovoth"), Names.soundOf("rehovot"));
        assertEquals(Names.soundOf("tzfat"), Names.soundOf("tsfat"));
        assertNotEquals(Names.soundOf("haifa"), Names.soundOf("eilat"));
    }

    @Test
    public void importedNamesAreTidied() {
        assertEquals("בי\"ס בר לב", GtfsImporter.clean(" בי''ס  בר לב "));
    }

    @Test
    public void namesWeekdays() {
        int sunday = TestFeed.SUNDAY;
        assertEquals(
                "Sun to Thu",
                Names.formatWeekdays(new int[] {sunday + 2, sunday + 3, sunday + 4, sunday + 7, sunday + 8}));
        assertEquals("Mon, Tue", Names.formatWeekdays(new int[] {sunday + 1, sunday + 2}));
        assertEquals(
                "Sun, Tue to Thu, Sat",
                Names.formatWeekdays(new int[] {sunday, sunday + 2, sunday + 3, sunday + 4, sunday + 6}));
        assertEquals("every day", Names.formatWeekdays(new int[] {1, 2, 3, 4, 5, 6, 7}));
    }
}
