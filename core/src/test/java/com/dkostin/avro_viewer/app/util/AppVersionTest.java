package com.dkostin.avro_viewer.app.util;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class AppVersionTest {

    @Test
    void resolvesFilteredPomVersion() {
        String version = AppVersion.get();
        assertNotNull(version);
        assertFalse(version.isBlank());
        assertNotEquals(AppVersion.FALLBACK_VERSION, version);
        assertFalse(version.startsWith("${"));
    }

    @Test
    void fallsBackToUnknownWhenUnfilteredOrMissing() {
        ByteArrayInputStream unfiltered = new ByteArrayInputStream(
                "app.version=${project.version}\n".getBytes(StandardCharsets.UTF_8)
        );
        assertEquals(AppVersion.FALLBACK_VERSION, AppVersion.resolve(unfiltered, null));
        assertEquals(AppVersion.FALLBACK_VERSION, AppVersion.resolve(null, "  "));
        assertEquals("2.3.4", AppVersion.resolve(null, "2.3.4"));
    }
}
