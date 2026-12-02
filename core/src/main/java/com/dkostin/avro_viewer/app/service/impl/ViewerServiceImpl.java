package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FilterPathValidator;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import com.dkostin.avro_viewer.app.domain.model.ExportScope;
import com.dkostin.avro_viewer.app.domain.model.ExportSnapshot;
import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.SearchRequest;
import com.dkostin.avro_viewer.app.domain.model.SearchResult;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.state.ViewerState;
import com.dkostin.avro_viewer.app.service.api.*;
import org.apache.avro.Schema;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Service orchestrating viewer state and coordinating Avro reading and exporting.
 * Uses atomic transitions on immutable ViewerState, committed only after operations succeed
 * and are confirmed non-stale.
 */
public class ViewerServiceImpl implements FileLoader, PageNavigator, SearchFacade, ExportFacade {

    private final AvroFileService fileService;
    private final ExportService exportService;
    private final FilterPredicateFactory predicateFactory;
    private final AtomicReference<ViewerState> state;

    public ViewerServiceImpl(AvroFileService fileService, ExportService exportService, FilterPredicateFactory predicateFactory) {
        this(fileService, exportService, ViewerState.initial(), predicateFactory);
    }

    public ViewerServiceImpl(AvroFileService fileService, ExportService exportService, ViewerState initialState, FilterPredicateFactory predicateFactory) {
        this.fileService = Objects.requireNonNull(fileService, "fileService");
        this.exportService = Objects.requireNonNull(exportService, "exportService");
        this.predicateFactory = Objects.requireNonNull(predicateFactory, "predicateFactory");
        this.state = new AtomicReference<>(initialState != null ? initialState : ViewerState.initial());
    }

    // ---------------- FileLoader ----------------

    @Override
    public boolean isFileOpen() {
        return state.get().isFileOpen();
    }

    @Override
    public Path getCurrentFile() {
        return state.get().file();
    }

    @Override
    public Page openFile(Path filePath) throws Exception {
        ViewerState s = state.get();
        Page firstPage = fileService.readPage(filePath, 0, s.pageSize());
        state.updateAndGet(curr -> curr.browsing(filePath, 0, curr.pageSize(), firstPage));
        return firstPage;
    }

    @Override
    public Page openFileStreaming(Path filePath,
                                  Consumer<Schema> onSchema,
                                  Consumer<List<Map<String, Object>>> onBatch,
                                  BooleanSupplier cancelSignal) throws Exception {
        Objects.requireNonNull(filePath, "filePath");
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        int pageSize = state.get().pageSize();
        Page firstPage = fileService.streamPage(filePath, 0, pageSize, onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> curr.browsing(filePath, 0, curr.pageSize(), firstPage));
        }
        return firstPage;
    }

    @Override
    public Page reloadFile() throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            throw new IllegalStateException("No file is currently open");
        }
        fileService.invalidate();
        Page firstPage = fileService.readPage(s.file(), 0, s.pageSize());
        state.updateAndGet(curr -> curr.browsing(curr.file(), 0, curr.pageSize(), firstPage));
        return firstPage;
    }

    @Override
    public Page reloadFileStreaming(Consumer<Schema> onSchema,
                                    Consumer<List<Map<String, Object>>> onBatch,
                                    BooleanSupplier cancelSignal) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            throw new IllegalStateException("No file is currently open");
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        fileService.invalidate();
        Page firstPage = fileService.streamPage(s.file(), 0, s.pageSize(), onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file())) return curr;
                return curr.browsing(curr.file(), 0, curr.pageSize(), firstPage);
            });
        }
        return firstPage;
    }

    @Override
    public AvroFileInfo getFileInfo() throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            throw new IllegalStateException("No file is currently open");
        }
        return fileService.readFileInfo(s.file());
    }

    @Override
    public long countRecords(Path filePath) throws Exception {
        Objects.requireNonNull(filePath, "filePath");
        return fileService.countRecords(filePath);
    }

    // ---------------- PageNavigator ----------------

    @Override
    public boolean hasNextPage() {
        return state.get().hasNext();
    }

    @Override
    public int getPageIndex() {
        return state.get().pageIndex();
    }

    @Override
    public int getPageSize() {
        return state.get().pageSize();
    }

    @Override
    public void setPageSize(int pageSize) {
        state.updateAndGet(curr -> curr.withPageSize(pageSize));
    }

    @Override
    public Page nextPage() throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode() || !s.hasNext()) {
            return null;
        }
        int target = s.pageIndex() + 1;
        Page page = fileService.readPage(s.file(), target, s.pageSize());
        state.updateAndGet(curr -> {
            if (!Objects.equals(curr.file(), s.file()) || curr.isSearchMode()) {
                return curr;
            }
            return curr.browsing(curr.file(), target, curr.pageSize(), page);
        });
        return page;
    }

    @Override
    public Page nextPageStreaming(Consumer<Schema> onSchema,
                                  Consumer<List<Map<String, Object>>> onBatch,
                                  BooleanSupplier cancelSignal) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode() || !s.hasNext()) {
            return null;
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        int target = s.pageIndex() + 1;
        Page page = fileService.streamPage(s.file(), target, s.pageSize(), onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file()) || curr.isSearchMode()) {
                    return curr;
                }
                return curr.browsing(curr.file(), target, curr.pageSize(), page);
            });
        }
        return page;
    }

    @Override
    public Page prevPage() throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode() || s.pageIndex() == 0) {
            return null;
        }
        int target = s.pageIndex() - 1;
        Page page = fileService.readPage(s.file(), target, s.pageSize());
        state.updateAndGet(curr -> {
            if (!Objects.equals(curr.file(), s.file()) || curr.isSearchMode()) {
                return curr;
            }
            return curr.browsing(curr.file(), target, curr.pageSize(), page);
        });
        return page;
    }

    @Override
    public Page prevPageStreaming(Consumer<Schema> onSchema,
                                  Consumer<List<Map<String, Object>>> onBatch,
                                  BooleanSupplier cancelSignal) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode() || s.pageIndex() == 0) {
            return null;
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        int target = s.pageIndex() - 1;
        Page page = fileService.streamPage(s.file(), target, s.pageSize(), onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file()) || curr.isSearchMode()) {
                    return curr;
                }
                return curr.browsing(curr.file(), target, curr.pageSize(), page);
            });
        }
        return page;
    }

    @Override
    public Page changePageSize(int newPageSize) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            state.updateAndGet(curr -> curr.withPageSize(newPageSize));
            return null;
        }
        Page page = fileService.readPage(s.file(), 0, newPageSize);
        state.updateAndGet(curr -> curr.browsing(curr.file(), 0, newPageSize, page));
        return page;
    }

    @Override
    public Page changePageSizeStreaming(int newPageSize,
                                        Consumer<Schema> onSchema,
                                        Consumer<List<Map<String, Object>>> onBatch,
                                        BooleanSupplier cancelSignal) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            state.updateAndGet(curr -> curr.withPageSize(newPageSize));
            return null;
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        Page page = fileService.streamPage(s.file(), 0, newPageSize, onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file())) return curr;
                return curr.browsing(curr.file(), 0, newPageSize, page);
            });
        }
        return page;
    }

    @Override
    public Page goToPage(int pageIndex) throws Exception {
        return goToPageInternal(pageIndex, null, null, null, false);
    }

    @Override
    public Page goToPageStreaming(int pageIndex,
                                  Consumer<Schema> onSchema,
                                  Consumer<List<Map<String, Object>>> onBatch,
                                  BooleanSupplier cancelSignal) throws Exception {
        return goToPageInternal(pageIndex, onSchema, onBatch, cancelSignal, true);
    }

    private Page goToPageInternal(int pageIndex,
                                  Consumer<Schema> onSchema,
                                  Consumer<List<Map<String, Object>>> onBatch,
                                  BooleanSupplier cancelSignal,
                                  boolean streaming) throws Exception {
        if (pageIndex < 0) {
            throw new IllegalArgumentException("pageIndex must be >= 0");
        }
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode()) {
            return null;
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        int target = pageIndex;
        OptionalInt knownTotalPages = totalPages();
        if (knownTotalPages.isPresent()) {
            target = Math.min(pageIndex, Math.max(0, knownTotalPages.getAsInt() - 1));
        }

        Page page = streaming
                ? fileService.streamPage(s.file(), target, s.pageSize(), onSchema, onBatch, cancelled)
                : fileService.readPage(s.file(), target, s.pageSize());

        if (knownTotalPages.isEmpty() && target > 0 && page.records().isEmpty() && !cancelled.getAsBoolean()) {
            long total = fileService.countRecords(s.file());
            int lastPage = total <= 0 ? 0 : (int) ((total + s.pageSize() - 1) / s.pageSize()) - 1;
            target = Math.max(0, lastPage);
            page = streaming
                    ? fileService.streamPage(s.file(), target, s.pageSize(), onSchema, onBatch, cancelled)
                    : fileService.readPage(s.file(), target, s.pageSize());
        }

        if (!cancelled.getAsBoolean()) {
            final int finalTarget = target;
            final Page finalPage = page;
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file()) || curr.isSearchMode()) {
                    return curr;
                }
                return curr.browsing(curr.file(), finalTarget, curr.pageSize(), finalPage);
            });
        }
        return page;
    }

    @Override
    public OptionalLong totalRecords() {
        ViewerState s = state.get();
        if (!s.isFileOpen() || s.isSearchMode()) {
            return OptionalLong.empty();
        }
        return fileService.knownRecordCount(s.file());
    }

    @Override
    public OptionalInt totalPages() {
        OptionalLong total = totalRecords();
        if (total.isEmpty()) {
            return OptionalInt.empty();
        }
        long count = total.getAsLong();
        if (count <= 0) {
            return OptionalInt.of(1);
        }
        int pageSize = state.get().pageSize();
        int pages = (int) ((count + pageSize - 1) / pageSize);
        return OptionalInt.of(pages);
    }

    // ---------------- SearchFacade ----------------

    @Override
    public boolean isSearchMode() {
        return state.get().isSearchMode();
    }

    @Override
    public int getMaxResults() {
        return state.get().maxResults();
    }

    @Override
    public int getDefaultMaxResults() {
        return ViewerState.DEFAULT_MAX_RESULTS;
    }

    @Override
    public SearchRequest prepareSearch(List<FilterGroup> groups, int maxResults) {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            throw new IllegalStateException("No file is currently open");
        }
        FilterPathValidator.validate(s.schema(), groups);
        return new SearchRequest(s.file(), s.schema(), groups, maxResults);
    }

    @Override
    public SearchResult executeSearch(SearchRequest request, SearchControl control) throws Exception {
        Objects.requireNonNull(request, "request cannot be null");
        return fileService.search(request.file(), request.groups(), request.maxResults(), control);
    }

    @Override
    public SearchResult executeSearchStreaming(SearchRequest request,
                                               Consumer<Schema> onSchema,
                                               Consumer<List<Map<String, Object>>> onBatch,
                                               SearchControl control) throws Exception {
        Objects.requireNonNull(request, "request cannot be null");
        return fileService.streamSearch(request.file(), request.groups(), request.maxResults(), onSchema, onBatch, control);
    }

    @Override
    public SearchResult executeSearch(SearchRequest request) throws Exception {
        return executeSearch(request, SearchControl.noop());
    }

    @Override
    public boolean commitSearch(SearchRequest request, SearchResult result) {
        Objects.requireNonNull(request, "request cannot be null");
        Objects.requireNonNull(result, "result cannot be null");
        while (true) {
            ViewerState current = state.get();
            if (!Objects.equals(current.file(), request.file())) {
                return false;
            }
            ViewerState updated = current.searching(request.groups(), request.maxResults(), result.schema());
            if (state.compareAndSet(current, updated)) {
                return true;
            }
        }
    }

    @Override
    public Page clearSearch() throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            state.updateAndGet(curr -> curr.browsing(null, 0, curr.pageSize(), null));
            return null;
        }
        Page page = fileService.readPage(s.file(), 0, s.pageSize());
        state.updateAndGet(curr -> curr.browsing(curr.file(), 0, curr.pageSize(), page));
        return page;
    }

    @Override
    public Page clearSearchStreaming(Consumer<Schema> onSchema,
                                     Consumer<List<Map<String, Object>>> onBatch,
                                     BooleanSupplier cancelSignal) throws Exception {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            state.updateAndGet(curr -> curr.browsing(null, 0, curr.pageSize(), null));
            return null;
        }
        BooleanSupplier cancelled = cancelSignal != null ? cancelSignal : () -> false;
        Page page = fileService.streamPage(s.file(), 0, s.pageSize(), onSchema, onBatch, cancelled);
        if (!cancelled.getAsBoolean()) {
            state.updateAndGet(curr -> {
                if (!Objects.equals(curr.file(), s.file())) return curr;
                return curr.browsing(curr.file(), 0, curr.pageSize(), page);
            });
        }
        return page;
    }

    // ---------------- ExportFacade ----------------

    @Override
    public void exportToJson(Path out, List<Map<String, Object>> rows) throws IOException {
        exportService.exportTableToJson(out, rows);
    }

    @Override
    public ExportSnapshot captureExportSnapshot(List<Map<String, Object>> currentRows) {
        ViewerState s = state.get();
        if (!s.isFileOpen()) {
            throw new IllegalStateException("No file is currently open");
        }
        return new ExportSnapshot(s.file(), s.groups(), s.isSearchMode(), s.pageIndex(), currentRows, s.schema());
    }

    @Override
    public List<String> getSampleRecords(ExportSnapshot snapshot, ExportScope scope, int count) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot cannot be null");
        if (count <= 0) {
            return List.of();
        }
        boolean reuseCurrentView = scope == ExportScope.CURRENT_VIEW
                || (scope == ExportScope.ALL_MATCHING
                    && snapshot.currentRows().size() >= count
                    && (snapshot.searchMode() || snapshot.pageIndex() == 0));
        RecordProviderFactory factory = reuseCurrentView
                ? () -> new RowListRecordProvider(snapshot.currentRows())
                : createRecordProviderFactory(snapshot, scope);
        List<String> samples = new ArrayList<>(count);
        try (RecordProvider provider = factory.create()) {
            while (provider.hasNext() && samples.size() < count) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new java.io.InterruptedIOException("Sample loading cancelled");
                }
                samples.add(provider.nextJsonRecord());
            }
        }
        return samples;
    }

    @Override
    public long exportToCsvStreaming(Path out, ExportSnapshot snapshot, ExportScope scope,
                                     FlatteningConfig config, char delimiter,
                                     ExportService.ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, snapshot, scope, config, delimiter, null, listener);
    }

    @Override
    public long exportToCsvStreaming(Path out, ExportSnapshot snapshot, ExportScope scope,
                                     FlatteningConfig config, char delimiter,
                                     List<String> selectedColumns,
                                     ExportService.ProgressListener listener) throws IOException {
        Objects.requireNonNull(snapshot, "snapshot cannot be null");
        RecordProviderFactory factory = createRecordProviderFactory(snapshot, scope);
        List<String> fixedColumns = resolveFixedColumns(snapshot, config, selectedColumns);
        long knownTotal = resolveKnownTotal(snapshot, scope);
        return exportService.exportToCsvStreaming(out, factory, config, delimiter, fixedColumns, knownTotal, listener);
    }

    private List<String> resolveFixedColumns(ExportSnapshot snapshot,
                                             FlatteningConfig config,
                                             List<String> selectedColumns) {
        if (selectedColumns != null && !selectedColumns.isEmpty()) {
            return selectedColumns;
        }
        if (config != null && !config.deepFlattening()
                && snapshot.schema() != null
                && snapshot.schema().getType() == Schema.Type.RECORD
                && !snapshot.schema().getFields().isEmpty()) {
            return snapshot.schema().getFields().stream()
                    .map(Schema.Field::name)
                    .toList();
        }
        return null;
    }

    private long resolveKnownTotal(ExportSnapshot snapshot, ExportScope scope) {
        if (scope == ExportScope.CURRENT_VIEW) {
            return snapshot.currentRows().size();
        }
        if (!snapshot.searchMode()) {
            return fileService.knownRecordCount(snapshot.file()).orElse(-1L);
        }
        return -1L;
    }

    private RecordProviderFactory createRecordProviderFactory(ExportSnapshot snapshot, ExportScope scope) {
        if (scope == ExportScope.CURRENT_VIEW) {
            return () -> new RowListRecordProvider(snapshot.currentRows());
        } else {
            return () -> new AvroRecordProvider(
                    snapshot.file(),
                    snapshot.searchMode() ? snapshot.groups() : List.of(),
                    predicateFactory
            );
        }
    }
}
