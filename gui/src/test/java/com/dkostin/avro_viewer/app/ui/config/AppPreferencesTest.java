package com.dkostin.avro_viewer.app.ui.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AppPreferencesTest {

    @Test
    void persistsThemePageSizeAndCsvDefaultsInMemory() {
        AppPreferences prefs = AppPreferences.inMemory();

        assertTrue(prefs.isDarkTheme());
        assertEquals(50, prefs.getPageSize());
        assertTrue(prefs.isCsvDeepFlattening());
        assertTrue(prefs.isCsvIndexBasedSuffixing());
        assertEquals("Comma (,)", prefs.getCsvDelimiterLabel());

        prefs.setDarkTheme(false);
        prefs.setPageSize(200);
        prefs.setCsvDeepFlattening(false);
        prefs.setCsvIndexBasedSuffixing(false);
        prefs.setCsvDelimiterLabel("Semicolon (;)");

        assertFalse(prefs.isDarkTheme());
        assertEquals(200, prefs.getPageSize());
        assertFalse(prefs.isCsvDeepFlattening());
        assertFalse(prefs.isCsvIndexBasedSuffixing());
        assertEquals("Semicolon (;)", prefs.getCsvDelimiterLabel());
    }
}
