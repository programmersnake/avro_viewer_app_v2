package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.domain.model.Page;
import org.apache.avro.Schema;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface PageNavigator {

    Page nextPage() throws Exception;

    default Page nextPageStreaming(Consumer<Schema> onSchema,
                                   Consumer<List<Map<String, Object>>> onBatch,
                                   BooleanSupplier cancelSignal) throws Exception {
        return nextPage();
    }

    Page prevPage() throws Exception;

    default Page prevPageStreaming(Consumer<Schema> onSchema,
                                   Consumer<List<Map<String, Object>>> onBatch,
                                   BooleanSupplier cancelSignal) throws Exception {
        return prevPage();
    }

    Page changePageSize(int newPageSize) throws Exception;

    default Page changePageSizeStreaming(int newPageSize,
                                         Consumer<Schema> onSchema,
                                         Consumer<List<Map<String, Object>>> onBatch,
                                         BooleanSupplier cancelSignal) throws Exception {
        return changePageSize(newPageSize);
    }

    Page goToPage(int pageIndex) throws Exception;

    default Page goToPageStreaming(int pageIndex,
                                   Consumer<Schema> onSchema,
                                   Consumer<List<Map<String, Object>>> onBatch,
                                   BooleanSupplier cancelSignal) throws Exception {
        return goToPage(pageIndex);
    }

    int getPageIndex();

    int getPageSize();

    void setPageSize(int pageSize);

    boolean hasNextPage();

    OptionalLong totalRecords();

    OptionalInt totalPages();
}
