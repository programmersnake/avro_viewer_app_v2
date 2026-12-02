package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterExpressionParser;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.SearchResult;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.file.CodecFactory;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StreamingAndConcurrencyIntegrationTest {

    @Test
    void streamPageAndStreamSearchEmitProgressiveBatchesAndHandleUtf8Maps(@TempDir Path tempDir) throws Exception {
        Schema attrsSchema = SchemaBuilder.map().values().stringType();
        Schema schema = SchemaBuilder.record("NodeTelemetry").fields()
                .requiredInt("seq")
                .requiredString("cluster")
                .name("attrs").type(attrsSchema).noDefault()
                .endRecord();

        Path file = tempDir.resolve("telemetry.avro");
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.setCodec(CodecFactory.snappyCodec());
            writer.create(schema, file.toFile());
            for (int i = 0; i < 240; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("seq", i);
                rec.put("cluster", i % 3 == 0 ? "alpha" : "beta");
                rec.put("attrs", Map.of("env", i % 2 == 0 ? "staging" : "prod"));
                writer.append(rec);
                if ((i + 1) % 40 == 0) {
                    writer.sync();
                }
            }
        }

        AvroFileServiceImpl service = new AvroFileServiceImpl(new FilterPredicateFactory());

        // 1. Progressive streamPage emits multiple batches summing to full page
        List<Integer> batchSizes = new ArrayList<>();
        List<Map<String, Object>> streamedRows = new ArrayList<>();
        AtomicInteger schemaCallbacks = new AtomicInteger(0);

        Page page = service.streamPage(
                file,
                0,
                120,
                s -> {
                    assertNotNull(s);
                    schemaCallbacks.incrementAndGet();
                },
                batch -> {
                    batchSizes.add(batch.size());
                    streamedRows.addAll(batch);
                },
                () -> false
        );

        assertEquals(1, schemaCallbacks.get());
        assertEquals(120, page.records().size());
        assertEquals(120, streamedRows.size());
        assertTrue(batchSizes.size() >= 2, "Expected progressive multi-batch flush, got " + batchSizes);
        assertTrue(page.hasNext());

        // 2. Real Avro Utf8 Map dot-path search works on serialized file
        List<FilterGroup> mapFilter = FilterExpressionParser.parse("cluster = alpha AND attrs.env = prod");
        List<Map<String, Object>> matchedViaStream = new ArrayList<>();
        SearchResult searchResult = service.streamSearch(
                file,
                mapFilter,
                500,
                _ -> {},
                matchedViaStream::addAll,
                SearchControl.noop()
        );

        // cluster=alpha (i % 3 == 0) AND env=prod (i % 2 == 1) -> i mod 6 == 3 -> 40 matches out of 240
        assertEquals(40, searchResult.records().size());
        assertEquals(40, matchedViaStream.size());
        assertEquals(240, searchResult.scanned());
    }

    @Test
    void concurrentMultiFileReadsAndSingleFlightCountingNeverCrossCorrupt(@TempDir Path tempDir) throws Exception {
        Schema schemaA = SchemaBuilder.record("DatasetA").fields().requiredInt("id").endRecord();
        Schema schemaB = SchemaBuilder.record("DatasetB").fields().requiredInt("id").endRecord();

        Path fileA = writeSimpleFile(tempDir.resolve("dataset_a.avro"), schemaA, 150);
        Path fileB = writeSimpleFile(tempDir.resolve("dataset_b.avro"), schemaB, 275);

        AvroFileServiceImpl service = new AvroFileServiceImpl(new FilterPredicateFactory());
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                final Path target = (i % 2 == 0) ? fileA : fileB;
                final long expectedTotal = (i % 2 == 0) ? 150L : 275L;
                tasks.add(() -> {
                    long count = service.countRecords(target);
                    assertEquals(expectedTotal, count);
                    Page p = service.streamPage(target, 1, 25, _ -> {}, _ -> {}, () -> false);
                    assertEquals(25, p.records().size());
                    assertEquals(25, p.records().getFirst().get("id"));
                    return null;
                });
            }

            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        }

        assertEquals(150L, service.knownRecordCount(fileA).orElseThrow());
        assertEquals(275L, service.knownRecordCount(fileB).orElseThrow());
    }

    @Test
    void streamPageAbortsPromptlyWhenCancelled(@TempDir Path tempDir) throws IOException {
        Schema schema = SchemaBuilder.record("Row").fields().requiredInt("id").endRecord();
        Path file = writeSimpleFile(tempDir.resolve("cancel.avro"), schema, 200);
        AvroFileServiceImpl service = new AvroFileServiceImpl(new FilterPredicateFactory());

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        assertThrows(InterruptedIOException.class, () -> service.streamPage(
                file,
                0,
                200,
                _ -> {},
                batch -> {
                    if (!batch.isEmpty()) {
                        cancelFlag.set(true);
                    }
                },
                cancelFlag::get
        ));
    }

    private static Path writeSimpleFile(Path file, Schema schema, int count) throws IOException {
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, file.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("id", i);
                writer.append(rec);
                if ((i + 1) % 30 == 0) {
                    writer.sync();
                }
            }
        }
        return file;
    }
}
