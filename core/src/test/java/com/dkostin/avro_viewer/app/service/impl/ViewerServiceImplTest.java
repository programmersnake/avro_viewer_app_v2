package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import com.dkostin.avro_viewer.app.domain.model.*;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterOption;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.service.api.ExportService;
import org.apache.avro.LogicalTypes;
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
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class ViewerServiceImplTest {

    private FakeAvroFileService fakeFileService;
    private FakeExportService fakeExportService;
    private ViewerServiceImpl viewerService;
    private Schema testSchema;

    @BeforeEach
    void setUp() {
        fakeFileService = new FakeAvroFileService();
        fakeExportService = new FakeExportService();
        FilterPredicateFactory predicateFactory = new FilterPredicateFactory();
        viewerService = new ViewerServiceImpl(fakeFileService, fakeExportService, predicateFactory);

        testSchema = SchemaBuilder.record("Test").fields()
                .requiredString("name")
                .requiredInt("age")
                .endRecord();
    }

    @Test
    void testOpenFileFailurePreservesPriorState() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        assertTrue(viewerService.isFileOpen());
        assertEquals(file1, viewerService.getCurrentFile());

        Path file2 = Path.of("file2.avro");
        fakeFileService.throwOnRead = true;

        assertThrows(IOException.class, () -> viewerService.openFile(file2));

        // State remains file1
        assertEquals(file1, viewerService.getCurrentFile());
        assertEquals(0, viewerService.getPageIndex());
    }

    @Test
    void testNextPageFailurePreservesPriorPageIndex() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        fakeFileService.throwOnRead = true;
        assertThrows(IOException.class, () -> viewerService.nextPage());

        assertEquals(0, viewerService.getPageIndex());
    }

    @Test
    void testPrevPageFailurePreservesPriorPageIndex() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        // Advance to page 1
        viewerService.nextPage();
        assertEquals(1, viewerService.getPageIndex());

        // Attempt prevPage with failure
        fakeFileService.throwOnRead = true;
        assertThrows(IOException.class, () -> viewerService.prevPage());

        assertEquals(1, viewerService.getPageIndex());
    }

    @Test
    void testChangePageSizeFailurePreservesPriorState() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        int originalPageSize = viewerService.getPageSize();
        fakeFileService.throwOnRead = true;
        assertThrows(IOException.class, () -> viewerService.changePageSize(100));

        assertEquals(originalPageSize, viewerService.getPageSize());
    }

    @Test
    void testPrepareExecuteAndCommitSearchLifecycle() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        List<FilterGroup> groups = List.of(new FilterGroup(List.of(
                new FilterCriterion(FilterOption.ofField("name"), MatchOperation.EQUALS, "Alice")
        )));

        // 1. Prepare search
        SearchRequest req = viewerService.prepareSearch(groups, 100);
        assertEquals(file1, req.file());
        assertFalse(viewerService.isSearchMode(), "State should NOT change during prepareSearch");

        // 2. Execute search
        SearchResult result = viewerService.executeSearch(req);
        assertNotNull(result);
        assertFalse(viewerService.isSearchMode(), "State should NOT change during executeSearch");

        // 3. Commit search
        boolean committed = viewerService.commitSearch(req, result);
        assertTrue(committed);
        assertTrue(viewerService.isSearchMode(), "State should be in SEARCH mode after successful commit");
    }

    @Test
    void testCommitSearchWithUserStoppedResult() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        List<FilterGroup> groups = List.of(new FilterGroup(List.of(
                new FilterCriterion(FilterOption.ofField("name"), MatchOperation.EQUALS, "Alice")
        )));

        SearchRequest req = viewerService.prepareSearch(groups, 100);
        SearchResult stoppedResult = new SearchResult(testSchema, List.of(Map.of("name", "Alice")),
                com.dkostin.avro_viewer.app.domain.model.StopReason.USER_STOPPED, 50, 0.5);

        boolean committed = viewerService.commitSearch(req, stoppedResult);
        assertTrue(committed, "Should commit user-stopped search result");
        assertTrue(viewerService.isSearchMode(), "Viewer state must enter search mode on user stop");
    }

    @Test
    void testCommitSearchStaleRejection() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        List<FilterGroup> groups = List.of(new FilterGroup(List.of(
                new FilterCriterion(FilterOption.ofField("name"), MatchOperation.EQUALS, "Alice")
        )));
        SearchRequest reqFile1 = viewerService.prepareSearch(groups, 100);

        // In the meantime, user opens file2
        Path file2 = Path.of("file2.avro");
        viewerService.openFile(file2);

        SearchResult resultFile1 = viewerService.executeSearch(reqFile1);
        boolean committed = viewerService.commitSearch(reqFile1, resultFile1);

        assertFalse(committed, "commitSearch should reject result from stale file");
        assertFalse(viewerService.isSearchMode(), "State should remain in browse mode for file2");
        assertEquals(file2, viewerService.getCurrentFile());
    }

    @Test
    void testPrepareSearchValidatesFields() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        List<FilterGroup> invalidGroups = List.of(new FilterGroup(List.of(
                new FilterCriterion(FilterOption.ofField("unknownProperty"), MatchOperation.EQUALS, "Val")
        )));

        assertThrows(InvalidFilterException.class, () -> viewerService.prepareSearch(invalidGroups, 100));
    }

    @Test
    void testReloadFileCallsInvalidateAndResets() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        viewerService.nextPage();
        assertEquals(1, viewerService.getPageIndex());

        Page reloaded = viewerService.reloadFile();
        assertNotNull(reloaded);
        assertTrue(fakeFileService.invalidated);
        assertEquals(0, viewerService.getPageIndex());
        assertFalse(viewerService.isSearchMode());
    }

    @Test
    void testExportSnapshotCurrentViewVsAllMatching() throws Exception {
        Path file1 = Path.of("file1.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        viewerService.openFile(file1);

        List<Map<String, Object>> visibleRows = List.of(
                Map.of("name", "Row1", "age", 25),
                Map.of("name", "Row2", "age", 30)
        );

        ExportSnapshot snapshot = viewerService.captureExportSnapshot(visibleRows);
        assertEquals(file1, snapshot.file());
        assertEquals(visibleRows, snapshot.currentRows());

        // CURRENT_VIEW samples
        List<String> currentSamples = viewerService.getSampleRecords(snapshot, ExportScope.CURRENT_VIEW, 10);
        assertEquals(2, currentSamples.size());
        assertTrue(currentSamples.getFirst().contains("Row1"));

        // ALL_MATCHING samples reuse currentRows when on page 0 and enough rows are already loaded
        List<String> allMatchingFastSamples = viewerService.getSampleRecords(snapshot, ExportScope.ALL_MATCHING, 2);
        assertEquals(2, allMatchingFastSamples.size());
        assertTrue(allMatchingFastSamples.getFirst().contains("Row1"));

        // ALL_MATCHING export
        viewerService.exportToCsvStreaming(Path.of("out.csv"), snapshot, ExportScope.ALL_MATCHING,
                new FlatteningConfig(true, true), ',', null);
        assertNotNull(fakeExportService.lastFactory);
    }

    @Test
    void testGetFileInfoThrowsWhenNoFileOpen() {
        assertThrows(IllegalStateException.class, () -> viewerService.getFileInfo());
    }

    @Test
    void testGetFileInfoReturnsInfoWhenFileOpen() throws Exception {
        Path file1 = Path.of("file1.avro");
        viewerService.openFile(file1);
        AvroFileInfo info = viewerService.getFileInfo();
        assertNotNull(info);
        assertEquals(file1, info.path());
    }

    @Test
    void testTotalRecordsAndTotalPages() throws Exception {
        Path file1 = Path.of("file1.avro");
        // No file open
        assertTrue(viewerService.totalRecords().isEmpty());
        assertTrue(viewerService.totalPages().isEmpty());

        viewerService.openFile(file1);
        // Known count not set yet
        assertTrue(viewerService.totalRecords().isEmpty());
        assertTrue(viewerService.totalPages().isEmpty());

        // Known count set
        fakeFileService.knownRecordCountResult = OptionalLong.of(125);
        assertEquals(125, viewerService.totalRecords().getAsLong());
        // Default page size is 50 -> ceil(125 / 50) = 3 pages
        assertEquals(3, viewerService.totalPages().getAsInt());

        // Count = 0 -> 1 page
        fakeFileService.knownRecordCountResult = OptionalLong.of(0);
        assertEquals(1, viewerService.totalPages().getAsInt());

        // Count = 150 -> 3 pages
        fakeFileService.knownRecordCountResult = OptionalLong.of(150);
        assertEquals(3, viewerService.totalPages().getAsInt());
    }

    @Test
    void testGoToPageClampsOutOfRangeAndRejectsNegative() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> viewerService.goToPage(-1));

        Path file1 = Path.of("sensors.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        fakeFileService.knownRecordCountResult = OptionalLong.of(150); // 3 pages at size 50
        viewerService.openFile(file1);

        viewerService.goToPage(1);
        assertEquals(1, viewerService.getPageIndex());

        // Jump beyond known totalPages -> clamps to pageIndex 2 (page 3 of 3)
        viewerService.goToPage(42);
        assertEquals(2, viewerService.getPageIndex());
        assertEquals(2, fakeFileService.lastRequestedPageIndex);

        // When known count is unavailable and target > 0 yields empty page, clamps via countRecords
        fakeFileService.knownRecordCountResult = OptionalLong.empty();
        fakeFileService.recordCountResult = 120; // 3 pages at size 50 -> last pageIndex 2
        viewerService.goToPage(10);
        assertEquals(2, viewerService.getPageIndex());
    }

    @Test
    void testIsolateObjectsDerivesSchemaColumnsAutomatically() throws Exception {
        Path file1 = Path.of("telemetry.avro");
        fakeFileService.nextPageResult = new Page(testSchema, List.of(), true);
        fakeFileService.knownRecordCountResult = OptionalLong.of(100);
        viewerService.openFile(file1);

        ExportSnapshot snapshot = viewerService.captureExportSnapshot(List.of(Map.of("name", "node-1", "age", 5)));
        assertEquals(testSchema, snapshot.schema());

        viewerService.exportToCsvStreaming(Path.of("out.csv"), snapshot, ExportScope.ALL_MATCHING,
                new FlatteningConfig(false, false), ',', null, null);

        assertEquals(List.of("name", "age"), fakeExportService.lastSelectedColumns);
        assertEquals(100L, fakeExportService.lastKnownTotal);
    }

    @Test
    void testDeepStaticSchemaResolvesFixedLeafColumnsForSinglePass() throws Exception {
        Schema metaSchema = SchemaBuilder.record("Meta").fields()
                .requiredString("env")
                .optionalString("zone")
                .endRecord();
        Schema nestedSchema = SchemaBuilder.record("StaticNested").fields()
                .requiredString("id")
                .name("meta").type(metaSchema).noDefault()
                .endRecord();

        Path file1 = Path.of("static.avro");
        fakeFileService.nextPageResult = new Page(nestedSchema, List.of(), true);
        fakeFileService.knownRecordCountResult = OptionalLong.of(50);
        viewerService.openFile(file1);

        ExportSnapshot snapshot = viewerService.captureExportSnapshot(List.of());
        viewerService.exportToCsvStreaming(Path.of("out.csv"), snapshot, ExportScope.ALL_MATCHING,
                new FlatteningConfig(true, true), ',', null, null);

        assertEquals(List.of("id", "meta.env", "meta.zone"), fakeExportService.lastSelectedColumns);
    }

    @Test
    void testStaticCsvExportPreservesBytesFixedAndDecimals(@TempDir Path tempDir) throws Exception {
        Schema fixed4 = SchemaBuilder.fixed("Tag4").size(4);
        Schema decimalBytes = LogicalTypes.decimal(10, 2).addToSchema(Schema.create(Schema.Type.BYTES));
        Schema decimalFixed = LogicalTypes.decimal(10, 2).addToSchema(SchemaBuilder.fixed("DecFixed").size(8));
        Schema schema = SchemaBuilder.record("BinaryRecord").fields()
                .requiredString("id")
                .requiredBytes("payload")
                .optionalBytes("optPayload")
                .name("tag").type(fixed4).noDefault()
                .name("price").type(decimalBytes).noDefault()
                .name("fixedPrice").type(decimalFixed).noDefault()
                .endRecord();

        byte[] payloadBytes = new byte[]{1, 2, 3, 4};
        byte[] optBytes = new byte[]{9, 8};
        byte[] tagBytes = new byte[]{10, 20, 30, 40};
        byte[] priceBytes = new BigDecimal("12.34").unscaledValue().toByteArray();
        byte[] fixedDecRaw = new BigDecimal("56.78").unscaledValue().toByteArray();
        byte[] fixedDecBytes = new byte[8];
        System.arraycopy(fixedDecRaw, 0, fixedDecBytes, 8 - fixedDecRaw.length, fixedDecRaw.length);

        Path avroFile = tempDir.resolve("binary.avro");
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, avroFile.toFile());
            GenericRecord rec = new GenericData.Record(schema);
            rec.put("id", "r1");
            rec.put("payload", ByteBuffer.wrap(payloadBytes));
            rec.put("optPayload", ByteBuffer.wrap(optBytes));
            rec.put("tag", new GenericData.Fixed(fixed4, tagBytes));
            rec.put("price", ByteBuffer.wrap(priceBytes));
            rec.put("fixedPrice", new GenericData.Fixed(decimalFixed, fixedDecBytes));
            writer.append(rec);
        }

        FilterPredicateFactory pf = new FilterPredicateFactory();
        AvroFileServiceImpl realFiles = new AvroFileServiceImpl(pf);
        ExportServiceImpl realExport = new ExportServiceImpl();
        ViewerServiceImpl realViewer = new ViewerServiceImpl(realFiles, realExport, pf);
        realViewer.openFile(avroFile);

        ExportSnapshot snapshot = realViewer.captureExportSnapshot(List.of());
        Path outCsv = tempDir.resolve("binary.csv");
        long written = realViewer.exportToCsvStreaming(
                outCsv, snapshot, ExportScope.ALL_MATCHING,
                new FlatteningConfig(true, true), ',', null, null
        );
        assertEquals(1L, written);

        List<String> lines = Files.readAllLines(outCsv);
        assertEquals(2, lines.size());
        assertEquals(
                "id,payload.__bytes_b64__,optPayload.__bytes_b64__,tag.__bytes_b64__,price,fixedPrice",
                lines.get(0)
        );
        String expectedRow = String.join(",",
                "r1",
                Base64.getEncoder().encodeToString(payloadBytes),
                Base64.getEncoder().encodeToString(optBytes),
                Base64.getEncoder().encodeToString(tagBytes),
                "12.34",
                "56.78"
        );
        assertEquals(expectedRow, lines.get(1));
    }

    private static class FakeAvroFileService implements AvroFileService {
        boolean throwOnRead = false;
        boolean invalidated = false;
        Page nextPageResult;

        AvroFileInfo fileInfoResult;
        long recordCountResult = 0;
        OptionalLong knownRecordCountResult = OptionalLong.empty();

        int lastRequestedPageIndex = -1;

        @Override
        public Page readPage(Path file, int pageIndex, int pageSize) throws IOException {
            if (throwOnRead) {
                throw new IOException("Simulated read failure");
            }
            lastRequestedPageIndex = pageIndex;
            return nextPageResult != null ? nextPageResult : new Page(null, List.of(), false);
        }

        @Override
        public SearchResult search(Path file, List<FilterGroup> groups, int maxResults, com.dkostin.avro_viewer.app.domain.model.SearchControl control) throws Exception {
            if (throwOnRead) {
                throw new IOException("Simulated search failure");
            }
            return new SearchResult(null, List.of(), false, 0);
        }

        @Override
        public AvroFileInfo readFileInfo(Path file) throws IOException {
            if (throwOnRead) {
                throw new IOException("Simulated read failure");
            }
            return fileInfoResult != null ? fileInfoResult : new AvroFileInfo(file, 100, java.nio.file.attribute.FileTime.fromMillis(0), "null",
                    SchemaBuilder.record("Test").fields().requiredString("name").endRecord(), Map.of());
        }

        @Override
        public long countRecords(Path file) throws IOException {
            if (throwOnRead) {
                throw new IOException("Simulated count failure");
            }
            return recordCountResult;
        }

        @Override
        public OptionalLong knownRecordCount(Path file) {
            return knownRecordCountResult;
        }

        @Override
        public void invalidate() {
            invalidated = true;
        }
    }

    private static class FakeExportService implements ExportService {
        com.dkostin.avro_viewer.app.service.api.RecordProviderFactory lastFactory;
        List<String> lastSelectedColumns;
        long lastKnownTotal = -1L;

        @Override
        public void exportTableToJson(Path out, List<Map<String, Object>> rows) {}

        @Override
        public long exportToCsvStreaming(Path out, com.dkostin.avro_viewer.app.service.api.RecordProviderFactory providerFactory, FlatteningConfig config, char delimiter, ProgressListener listener) {
            return exportToCsvStreaming(out, providerFactory, config, delimiter, null, -1L, listener);
        }

        @Override
        public long exportToCsvStreaming(Path out, com.dkostin.avro_viewer.app.service.api.RecordProviderFactory providerFactory, FlatteningConfig config, char delimiter, List<String> selectedColumns, long knownTotal, ProgressListener listener) {
            this.lastFactory = providerFactory;
            this.lastSelectedColumns = selectedColumns;
            this.lastKnownTotal = knownTotal;
            return 0;
        }

        @Override
        public long exportToCsvStreaming(java.io.Writer out, com.dkostin.avro_viewer.app.service.api.RecordProviderFactory providerFactory, FlatteningConfig config, char delimiter, ProgressListener listener) {
            this.lastFactory = providerFactory;
            return 0;
        }
    }
}
