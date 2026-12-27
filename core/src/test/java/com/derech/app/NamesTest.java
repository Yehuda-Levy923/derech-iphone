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
}
