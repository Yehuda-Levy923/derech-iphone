package com.derech.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class JsonReaderTest {
    private static JsonReader read(String text) {
        return new JsonReader(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void readsNestedValues() throws IOException {
        Object root = read("{\"bus\": {\"line\": \"18\", \"delay\": -40, \"stop\": null}}")
                .value();

        assertEquals("18", JsonReader.string(root, "bus", "line"));
        assertEquals(-40, JsonReader.integer(root, 0, "bus", "delay"));
        assertNull(JsonReader.string(root, "bus", "stop"));
        assertNull(JsonReader.path(root, "train", "line"));
    }

    @Test
    public void unescapesStrings() throws IOException {
        Object root = read("{\"name\": \"a\\\"b\\n\\u05d0\"}").value();

        assertEquals("a\"b\nא", JsonReader.string(root, "name"));
    }

    @Test
    public void passesOnListItemsOneAtATime() throws IOException {
        List<Object> items = new ArrayList<>();

        read("{\"outer\": {\"items\": [\"a\", \"b\"], \"other\": [\"c\"]}}").forEachItem("items", items::add);

        assertEquals(2, items.size());
        assertEquals("b", items.get(1));
    }

    @Test
    public void rejectsTextThatIsCutShort() {
        assertThrows(IOException.class, () -> read("{\"items\": [1, 2").value());
    }

    @Test
    public void readsTimestampsWithTheirOffset() {
        assertEquals(1780812000L, JsonReader.timestamp("2026-06-07T09:00:00+03:00"));
        assertEquals(0, JsonReader.timestamp("soon"));
    }
}
