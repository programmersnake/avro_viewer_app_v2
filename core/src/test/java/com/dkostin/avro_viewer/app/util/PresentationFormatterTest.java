package com.dkostin.avro_viewer.app.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PresentationFormatterTest {

    @Test
    void testFormatBigDecimal() {
        assertNull(PresentationFormatter.formatBigDecimal(null));
        assertEquals("50", PresentationFormatter.formatBigDecimal(new BigDecimal("50.000")));
        assertEquals("0.5", PresentationFormatter.formatBigDecimal(new BigDecimal("0.50")));
        assertEquals("100", PresentationFormatter.formatBigDecimal(new BigDecimal("1E+2")));
    }

    @Test
    void testFormatValue() {
        assertEquals("", PresentationFormatter.formatValue(null));
        assertEquals("ACTIVE", PresentationFormatter.formatValue(Status.ACTIVE));
        assertEquals("hello", PresentationFormatter.formatValue(new StringBuilder("hello")));
        assertEquals("50", PresentationFormatter.formatValue(new BigDecimal("50.000")));
        assertEquals("true", PresentationFormatter.formatValue(true));
        assertEquals("123", PresentationFormatter.formatValue(123));
    }

    @Test
    void testFormatFileSize() {
        assertEquals("0 B", PresentationFormatter.formatFileSize(-5));
        assertEquals("0 B", PresentationFormatter.formatFileSize(0));
        assertEquals("512 B", PresentationFormatter.formatFileSize(512));
        assertEquals("1.0 KB (1,024 bytes)", PresentationFormatter.formatFileSize(1024));
        assertEquals("14.8 MB (15,518,720 bytes)", PresentationFormatter.formatFileSize(15_518_720));
        assertEquals("2.0 GB (2,147,483,648 bytes)", PresentationFormatter.formatFileSize(2L * 1024 * 1024 * 1024));
    }

    @Test
    void testFormatCount() {
        assertEquals("Unknown", PresentationFormatter.formatCount(-1));
        assertEquals("0", PresentationFormatter.formatCount(0));
        assertEquals("1,234", PresentationFormatter.formatCount(1234));
        assertEquals("1,234,567", PresentationFormatter.formatCount(1_234_567));
    }

    @Test
    void testFormatDateTime() {
        assertEquals("—", PresentationFormatter.formatDateTime(null));
        java.time.Instant instant = java.time.Instant.parse("2026-10-03T12:00:00Z");
        String formatted = PresentationFormatter.formatDateTime(instant);
        // Should contain year and month/day
        org.junit.jupiter.api.Assertions.assertTrue(formatted.startsWith("2026-10-03"));
    }

    @Test
    void testFormatLogicalTemporal() {
        var tsMillis = org.apache.avro.LogicalTypes.timestampMillis()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.LONG));
        var tsMicros = org.apache.avro.LogicalTypes.timestampMicros()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.LONG));
        var localTsMillis = org.apache.avro.LogicalTypes.localTimestampMillis()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.LONG));
        var localTsMicros = org.apache.avro.LogicalTypes.localTimestampMicros()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.LONG));
        var dateSchema = org.apache.avro.LogicalTypes.date()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.INT));
        var timeMillis = org.apache.avro.LogicalTypes.timeMillis()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.INT));
        var timeMicros = org.apache.avro.LogicalTypes.timeMicros()
                .addToSchema(org.apache.avro.Schema.create(org.apache.avro.Schema.Type.LONG));

        assertEquals("2026-10-03T12:00:00Z",
                PresentationFormatter.formatLogicalTemporal(1_791_028_800_000L, tsMillis));
        assertEquals("2026-10-03T12:00:00.000001Z",
                PresentationFormatter.formatLogicalTemporal(1_791_028_800_000_001L, tsMicros));

        String localMillis = PresentationFormatter.formatLogicalTemporal(1_791_028_800_123L, localTsMillis);
        assertEquals("2026-10-03T12:00:00.123", localMillis);
        org.junit.jupiter.api.Assertions.assertFalse(localMillis.endsWith("Z"));

        String negLocalMillis = PresentationFormatter.formatLogicalTemporal(-1L, localTsMillis);
        assertEquals("1969-12-31T23:59:59.999", negLocalMillis);
        org.junit.jupiter.api.Assertions.assertFalse(negLocalMillis.endsWith("Z"));

        String localMicros = PresentationFormatter.formatLogicalTemporal(1_791_028_800_000_001L, localTsMicros);
        assertEquals("2026-10-03T12:00:00.000001", localMicros);
        org.junit.jupiter.api.Assertions.assertFalse(localMicros.endsWith("Z"));

        assertEquals("1970-01-02", PresentationFormatter.formatLogicalTemporal(1L, dateSchema));
        assertEquals("00:00:01.500", PresentationFormatter.formatLogicalTemporal(1_500, timeMillis));
        assertEquals("00:00:01.000002", PresentationFormatter.formatLogicalTemporal(1_000_002L, timeMicros));
    }

    enum Status {ACTIVE, INACTIVE}
}
