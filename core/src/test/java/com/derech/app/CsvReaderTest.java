package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class CsvReaderTest {
    private static CsvReader read(String text) throws IOException {
        return new CsvReader(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void findsColumnsByNameAfterAByteOrderMark() throws IOException {
        CsvReader csv = read("\uFEFFstop_id,stop_name\r\n12,תחנה\r\n");

        assertTrue(csv.next());
        assertEquals(12, csv.integer(csv.column("stop_id"), -1));
        assertEquals("תחנה", csv.text(csv.column("stop_name")));
        assertEquals(-1, csv.column("stop_lat"));
        assertFalse(csv.next());
    }

    @Test
    public void readsQuotedFields() throws IOException {
        CsvReader csv = read("a,b\n\"one, \"\"two\"\"\",3\n");

        assertTrue(csv.next());
        assertEquals("one, \"two\"", csv.text(0));
        assertEquals(3, csv.integer(1, -1));
    }

    @Test
    public void readsTimesPastMidnight() throws IOException {
        CsvReader csv = read("time\n25:10:05\n");

        assertTrue(csv.next());
        assertEquals(25 * 3600 + 10 * 60 + 5, csv.timeOfDay(0));
    }

    @Test
    public void readsCoordinatesAsMillionths() throws IOException {
        CsvReader csv = read("lat,lon\n31.5,-0.1234567\n");

        assertTrue(csv.next());
        assertEquals(31500000, csv.microDegrees(0));
        assertEquals(-123456, csv.microDegrees(1));
    }

    @Test
    public void readsFilesLargerThanItsBuffer() throws IOException {
        int rows = 100000;
        StringBuilder text = new StringBuilder("id,name\n");
        for (int i = 0; i < rows; i++) {
            text.append(i).append(",row ").append(i).append('\n');
        }
        CsvReader csv = read(text.toString());

        for (int i = 0; i < rows; i++) {
            assertTrue(csv.next());
            assertEquals(i, csv.integer(0, -1));
            assertEquals("row " + i, csv.text(1));
        }
        assertFalse(csv.next());
    }
}
