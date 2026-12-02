package com.dkostin.avro_viewer.app.service.impl;

import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import com.dkostin.avro_viewer.app.service.api.ExportService;
import com.dkostin.avro_viewer.app.service.api.RecordProvider;
import com.dkostin.avro_viewer.app.service.api.RecordProviderFactory;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.StructuralFlatteningEngine;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SequenceWriter;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.csv.CsvMapper;
import tools.jackson.dataformat.csv.CsvSchema;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ExportServiceImpl implements ExportService {

    private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    private static final CsvMapper CSV_MAPPER = new CsvMapper();

    @Override
    public void exportTableToJson(Path out, List<Map<String, Object>> rows) throws IOException {
        AtomicFileWriter.write(out, tmp -> {
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                JsonSerializer.writeJsonSafe(w, rows);
            }
        });
    }

    @Override
    public long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, null, -1L, listener);
    }

    @Override
    public long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, List<String> selectedColumns, ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, selectedColumns, -1L, listener);
    }

    @Override
    public long exportToCsvStreaming(Path out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, List<String> selectedColumns, long knownTotal,
                                     ProgressListener listener) throws IOException {
        long[] recordsWritten = new long[1];

        AtomicFileWriter.write(out, tmp -> {
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                recordsWritten[0] = exportToCsvStreaming(w, providerFactory, config, delimiter, selectedColumns, knownTotal, listener);
            }
        });

        return recordsWritten[0];
    }

    @Override
    public long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, null, -1L, listener);
    }

    @Override
    public long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, List<String> selectedColumns, ProgressListener listener) throws IOException {
        return exportToCsvStreaming(out, providerFactory, config, delimiter, selectedColumns, -1L, listener);
    }

    @Override
    public long exportToCsvStreaming(Writer out, RecordProviderFactory providerFactory, FlatteningConfig config,
                                     char delimiter, List<String> selectedColumns, long knownTotal,
                                     ProgressListener listener) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Export cancelled by user");
        }

        LinkedHashSet<String> fixedHeaders = normalizeSelectedColumns(selectedColumns);
        if (!fixedHeaders.isEmpty()) {
            // Single-pass streaming fast path: target columns are already known
            try (RecordProvider provider = providerFactory.create()) {
                if (!provider.hasNext()) {
                    return 0;
                }
                return writeCsvPass(out, provider, config, delimiter, fixedHeaders, Set.copyOf(fixedHeaders), knownTotal, listener);
            }
        }

        // Two-pass path: discover dynamic flattened columns before writing CSV
        LinkedHashSet<String> headerKeys = new LinkedHashSet<>();
        long count = 0;
        try (RecordProvider provider = providerFactory.create()) {
            while (provider.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Export cancelled by user");
                }
                String json = provider.nextJsonRecord();
                JsonNode node = JSON_MAPPER.readTree(json);
                Map<String, String> flatRow = StructuralFlatteningEngine.flatten(node, config);
                headerKeys.addAll(flatRow.keySet());
                count++;
                if (listener != null) {
                    listener.onProgress(1, count, knownTotal);
                }
            }
        }

        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Export cancelled by user");
        }

        if (headerKeys.isEmpty()) {
            return 0;
        }

        try (RecordProvider provider = providerFactory.create()) {
            return writeCsvPass(out, provider, config, delimiter, headerKeys, null, count, listener);
        }
    }

    @Override
    public String formatCsv(List<Map<String, String>> flatRows, List<String> headers, char delimiter) throws IOException {
        if (flatRows == null || flatRows.isEmpty() || headers == null || headers.isEmpty()) {
            return "";
        }
        CsvSchema csvSchema = buildCsvSchema(headers, delimiter);
        Set<String> allowed = Set.copyOf(headers);
        StringWriter sw = new StringWriter();
        try (SequenceWriter seqWriter = CSV_MAPPER.writer(csvSchema).writeValues(sw)) {
            for (Map<String, String> row : flatRows) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("CSV formatting cancelled");
                }
                Map<String, String> projected = new java.util.LinkedHashMap<>(row);
                projected.keySet().retainAll(allowed);
                seqWriter.write(projected);
            }
        }
        return sw.toString();
    }

    private static CsvSchema buildCsvSchema(Collection<String> headerKeys, char delimiter) {
        CsvSchema.Builder schemaBuilder = CsvSchema.builder();
        for (String h : headerKeys) {
            schemaBuilder.addColumn(h);
        }
        return schemaBuilder.build()
                .withHeader()
                .withColumnSeparator(delimiter);
    }

    private static long writeCsvPass(Writer out,
                                     RecordProvider provider,
                                     FlatteningConfig config,
                                     char delimiter,
                                     Collection<String> headerKeys,
                                     Set<String> filterKeys,
                                     long totalRecords,
                                     ProgressListener listener) throws IOException {
        CsvSchema csvSchema = buildCsvSchema(headerKeys, delimiter);

        long current = 0;
        try (SequenceWriter seqWriter = CSV_MAPPER.writer(csvSchema).writeValues(out)) {
            while (provider.hasNext()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Export cancelled by user");
                }
                String json = provider.nextJsonRecord();
                JsonNode node = JSON_MAPPER.readTree(json);
                Map<String, String> flatRow = StructuralFlatteningEngine.flatten(node, config);
                if (filterKeys != null) {
                    flatRow.keySet().retainAll(filterKeys);
                }
                seqWriter.write(flatRow);
                current++;
                if (listener != null) {
                    listener.onProgress(2, current, totalRecords);
                }
            }
        }

        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Export cancelled by user");
        }

        return current;
    }

    private static LinkedHashSet<String> normalizeSelectedColumns(List<String> selectedColumns) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (selectedColumns != null) {
            for (String col : selectedColumns) {
                if (col != null && !col.isEmpty()) {
                    result.add(col);
                }
            }
        }
        return result;
    }
}
