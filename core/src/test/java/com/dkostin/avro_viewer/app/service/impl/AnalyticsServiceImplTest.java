package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterExpressionParser;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsServiceImplTest {

    private AnalyticsServiceImpl analytics;
    private Schema schemaV1;
    private Schema schemaV2;

    @BeforeEach
    void setUp() {
        FilterPredicateFactory pf = new FilterPredicateFactory();
        AvroFileServiceImpl fileService = new AvroFileServiceImpl(pf);
        analytics = new AnalyticsServiceImpl(fileService, pf);

        schemaV1 = SchemaBuilder.record("TelemetryEvent").fields()
                .requiredInt("seq")
                .requiredString("region")
                .optionalString("note")
                .requiredDouble("metric")
                .endRecord();

        schemaV2 = SchemaBuilder.record("TelemetryEvent").fields()
                .requiredInt("seq")
                .requiredString("region")
                .optionalDouble("metric")
                .requiredString("firmware")
                .endRecord();
    }

    @Test
    void sampleHeadAndSeededRandomReservoir(@TempDir Path tempDir) throws Exception {
        Path file = writeSampleFile(tempDir.resolve("events.avro"), schemaV1, 40);

        AnalyticsService.SampleReport head = analytics.sample(file, 5, false, null, List.of("seq", "region"));
        assertEquals(5, head.records().size());
        assertEquals(0, head.records().getFirst().get("seq"));
        assertEquals(4, head.records().getLast().get("seq"));
        assertEquals(2, head.records().getFirst().size());

        AnalyticsService.SampleReport randA = analytics.sample(file, 8, true, 12345L, List.of());
        AnalyticsService.SampleReport randB = analytics.sample(file, 8, true, 12345L, List.of());
        assertEquals(8, randA.records().size());
        assertEquals(40, randA.scannedRecords());
        assertEquals(randA.records(), randB.records());
    }

    @Test
    void statsAndDistinctComputeCountsNullsMinMax(@TempDir Path tempDir) throws Exception {
        Path file = writeSampleFile(tempDir.resolve("stats.avro"), schemaV1, 20);

        AnalyticsService.StatsReport stats = analytics.stats(file, List.of("seq", "region", "note", "metric"), 0);
        assertEquals(20, stats.scannedRecords());
        assertEquals(4, stats.fields().size());

        AnalyticsService.FieldStats seqStats = stats.fields().get(0);
        assertEquals(20, seqStats.nonNullCount());
        assertEquals(0, seqStats.nullCount());
        assertEquals(20, seqStats.distinctCount());
        assertEquals("0", seqStats.min());
        assertEquals("19", seqStats.max());

        AnalyticsService.FieldStats noteStats = stats.fields().get(2);
        assertEquals(10, noteStats.nonNullCount());
        assertEquals(10, noteStats.nullCount());

        AnalyticsService.DistinctReport distinct = analytics.distinct(
                file,
                "region",
                FilterExpressionParser.parse("seq > 9"),
                10
        );
        assertEquals(20, distinct.scannedRecords());
        assertEquals(10, distinct.matchedRecords());
        assertEquals(2, distinct.distinctTotal());
        assertEquals(5, distinct.topValues().getFirst().count());
        assertEquals(50.0, distinct.topValues().getFirst().percentage());
    }

    @Test
    void diffReportsRecordDeltaAndSchemaChanges(@TempDir Path tempDir) throws Exception {
        Path fileA = writeSampleFile(tempDir.resolve("a.avro"), schemaV1, 12);
        Path fileB = tempDir.resolve("b.avro");
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schemaV2))) {
            writer.create(schemaV2, fileB.toFile());
            for (int i = 0; i < 5; i++) {
                GenericRecord rec = new GenericData.Record(schemaV2);
                rec.put("seq", i);
                rec.put("region", "west");
                rec.put("metric", i * 1.5);
                rec.put("firmware", "v2.1");
                writer.append(rec);
            }
        }

        AnalyticsService.DiffReport diff = analytics.diff(fileA, fileB);
        assertEquals(12, diff.leftRecordCount());
        assertEquals(5, diff.rightRecordCount());
        assertTrue(diff.schemaDiffs().stream().anyMatch(d -> d.path().equals("note") && d.changeKind().equals("REMOVED")));
        assertTrue(diff.schemaDiffs().stream().anyMatch(d -> d.path().equals("firmware") && d.changeKind().equals("ADDED")));
        assertTrue(diff.schemaDiffs().stream().anyMatch(d -> d.path().equals("metric") && d.changeKind().equals("CHANGED")));
    }

    private static Path writeSampleFile(Path file, Schema schema, int count) throws IOException {
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, file.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("seq", i);
                rec.put("region", (i % 2 == 0) ? "north" : "south");
                rec.put("note", (i % 2 == 0) ? "tag-" + i : null);
                rec.put("metric", i * 2.5);
                writer.append(rec);
            }
        }
        return file;
    }
}
