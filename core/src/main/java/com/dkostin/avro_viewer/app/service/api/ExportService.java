package com.dkostin.avro_viewer.app.service.api;

import com.dkostin.avro_viewer.app.config.FlatteningConfig;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface ExportService {

    @FunctionalInterface
    interface ProgressListener {
        void onProgress(int pass, long current, long total);
    }

    void exportTableToJson(Path out, List<Map<String, Object>> rows) throws IOException;

    default long exportToJsonStreaming(Path out, RecordProviderFactory providerFactory,
                                       boolean jsonLines, long knownTotal,
                                       ProgressListener listener) throws IOException {
        throw new UnsupportedOperationException("exportToJsonStreaming not implemented");
    }

    long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory,
                              FlatteningConfig config, char delimiter,
                              ProgressListener listener) throws IOException;

    default long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory,
                                      FlatteningConfig config, char delimiter,
                                      List<String> selectedColumns,
                                      ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, listener);
    }

    default long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory,
                                      FlatteningConfig config, char delimiter,
                                      List<String> selectedColumns,
                                      long knownTotal,
                                      ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, selectedColumns, listener);
    }

    long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory,
                              FlatteningConfig config, char delimiter,
                              ProgressListener listener) throws IOException;

    default long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory,
                                      FlatteningConfig config, char delimiter,
                                      List<String> selectedColumns,
                                      ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, listener);
    }

    default long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory,
                                      FlatteningConfig config, char delimiter,
                                      List<String> selectedColumns,
                                      long knownTotal,
                                      ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, selectedColumns, listener);
    }

    /** Formats already-flattened rows directly into CSV text for the preview dialog. */
    default String formatCsv(List<Map<String, String>> flatRows, List<String> headers, char delimiter) throws IOException {
        throw new UnsupportedOperationException("formatCsv not implemented");
    }
}
