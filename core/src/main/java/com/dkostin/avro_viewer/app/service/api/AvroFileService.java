package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.SearchResult;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import org.apache.avro.Schema;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface AvroFileService {

    Page readPage(Path file, int pageIndex, int pageSize) throws IOException;

    default Page streamPage(Path file,
                            int pageIndex,
                            int pageSize,
                            Consumer<Schema> onSchema,
                            Consumer<List<Map<String, Object>>> onBatch,
                            BooleanSupplier cancelSignal) throws IOException {
        return readPage(file, pageIndex, pageSize);
    }

    SearchResult search(Path file, List<FilterGroup> groups, int maxResults, SearchControl control) throws Exception;

    default SearchResult search(Path file, List<FilterGroup> groups, int maxResults) throws Exception {
        return search(file, groups, maxResults, SearchControl.noop());
    }

    default SearchResult streamSearch(Path file,
                                      List<FilterGroup> groups,
                                      int maxResults,
                                      Consumer<Schema> onSchema,
                                      Consumer<List<Map<String, Object>>> onBatch,
                                      SearchControl control) throws Exception {
        return search(file, groups, maxResults, control);
    }

    default SearchResult streamSearch(Path file,
                                      List<FilterGroup> groups,
                                      long startRecord,
                                      int maxResults,
                                      Consumer<Schema> onSchema,
                                      Consumer<List<Map<String, Object>>> onBatch,
                                      SearchControl control) throws Exception {
        return streamSearch(file, groups, maxResults, onSchema, onBatch, control);
    }

    default void streamQuery(Path file,
                             List<FilterGroup> groups,
                             long offset,
                             long limit,
                             Consumer<Schema> onSchema,
                             Consumer<Map<String, Object>> onMatch,
                             SearchControl control) throws Exception {
        throw new UnsupportedOperationException("streamQuery is not implemented");
    }

    AvroFileInfo readFileInfo(Path file) throws IOException;

    long countRecords(Path file) throws IOException;

    OptionalLong knownRecordCount(Path file);

    /**
     * Clears cached pages, block indexes, and closes any active reader session.
     */
    void invalidate();
}
