package com.dkostin.avro_viewer.app.ui.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AppPreferencesTest {

    @Test
    void persistsThemePageSizeAndCsvDefaultsInMemory(@TempDir Path tempDir) {
        AppPreferences prefs = AppPreferences.inMemory();

        assertTrue(prefs.isDarkTheme());
        assertEquals(50, prefs.getPageSize());
        assertTrue(prefs.isCsvDeepFlattening());
        assertTrue(prefs.isCsvIndexBasedSuffixing());
        assertEquals("Comma (,)", prefs.getCsvDelimiterLabel());
        assertTrue(prefs.getLastDirectory().isEmpty());

        prefs.setDarkTheme(false);
        prefs.setPageSize(200);
        prefs.setCsvDeepFlattening(false);
        prefs.setCsvIndexBasedSuffixing(false);
        prefs.setCsvDelimiterLabel("Semicolon (;)");
        prefs.setLastDirectory(tempDir);

        assertFalse(prefs.isDarkTheme());
        assertEquals(200, prefs.getPageSize());
        assertFalse(prefs.isCsvDeepFlattening());
        assertFalse(prefs.isCsvIndexBasedSuffixing());
        assertEquals("Semicolon (;)", prefs.getCsvDelimiterLabel());
        assertEquals(tempDir.toAbsolutePath().normalize(), prefs.getLastDirectory().orElseThrow());
    }
}
