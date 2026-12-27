package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.domain.model.Page;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.SearchRequest;
import com.dkostin.avro_viewer.app.domain.model.SearchResult;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import org.apache.avro.Schema;

import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface SearchFacade {

    /**
     * FX thread. Captures the open file + schema and validates filter paths.
     * Throws InvalidFilterException if filter paths are invalid.
     */
    SearchRequest prepareSearch(List<FilterGroup> groups, int maxResults);

    /**
     * Any thread. Pure: does not read or modify viewer state.
     */
    SearchResult executeSearch(SearchRequest request, SearchControl control) throws Exception;

    default SearchResult executeSearchStreaming(SearchRequest request,
                                                Consumer<Schema> onSchema,
                                                Consumer<List<Map<String, Object>>> onBatch,
                                                SearchControl control) throws Exception {
        return executeSearch(request, control);
    }

    default SearchResult executeSearchStreaming(SearchRequest request,
                                                long startRecord,
                                                Consumer<Schema> onSchema,
                                                Consumer<List<Map<String, Object>>> onBatch,
                                                SearchControl control) throws Exception {
        return executeSearchStreaming(request, onSchema, onBatch, control);
    }

    default SearchResult executeSearch(SearchRequest request) throws Exception {
        return executeSearch(request, SearchControl.noop());
    }

    /**
     * FX thread. Enters search mode if request.file() is still the open file; returns false if stale.
     */
    boolean commitSearch(SearchRequest request, SearchResult result);

    Page clearSearch() throws Exception;

    default Page clearSearchStreaming(Consumer<Schema> onSchema,
                                      Consumer<List<Map<String, Object>>> onBatch,
                                      BooleanSupplier cancelSignal) throws Exception {
        return clearSearch();
    }

    boolean isSearchMode();

    int getMaxResults();

    int getDefaultMaxResults();
}
