package com.emsi.backend;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class AppTest {

    @Test
    public void buildHealthJsonWhenDatabaseConnected() {
        String json = App.buildHealthJson(true, "2026-12-22T10:00:00Z");
        assertTrue(json.contains("\"status\":\"UP\""));
        assertTrue(json.contains("\"service\":\"backend\""));
        assertTrue(json.contains("\"db\":\"connected\""));
    }

    @Test
    public void buildHealthJsonWhenDatabaseDisconnected() {
        String json = App.buildHealthJson(false, "2026-12-22T10:00:00Z");
        assertTrue(json.contains("\"status\":\"DEGRADED\""));
        assertTrue(json.contains("\"db\":\"disconnected\""));
    }

    @Test
    public void extractTitleParsesValidJson() {
        assertEquals("Push Docker image", App.extractTitle("{\"title\":\"Push Docker image\"}"));
        assertEquals("Line \"1\"", App.extractTitle("{\"title\": \"Line \\\"1\\\"\"}"));
        assertNull(App.extractTitle("{\"name\":\"missing title\"}"));
        assertNull(App.extractTitle(null));
    }

    @Test
    public void escapeJsonHandlesSpecialCharacters() {
        assertEquals("a\\\"b\\\\c\\n", App.escapeJson("a\"b\\c\n"));
    }
}
