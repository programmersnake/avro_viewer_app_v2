package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.config.FilterPathValidator;
import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;
import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.domain.model.SearchControl;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.service.api.ExportService;
import com.dkostin.avro_viewer.app.service.api.RecordProvider;
import com.dkostin.avro_viewer.app.service.api.RecordProviderFactory;
import com.dkostin.avro_viewer.app.service.impl.AtomicFileWriter;
import com.dkostin.avro_viewer.app.service.impl.AvroRecordProvider;
import com.dkostin.avro_viewer.app.service.impl.ExportServiceImpl;
import com.dkostin.avro_viewer.app.util.FieldProjector;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.StructuralFlatteningEngine;
import org.apache.avro.Schema;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class QueryCommand {

    private QueryCommand() {}

    public static int execute(String[] args, AvroFileService fileService, PrintStream out, PrintStream err) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags(
                "--where", "--filter", "--select", "--limit", "--offset",
                "--count-only", "--format", "--delimiter", "--output", "--help", "-h"
        );
        if (parsed.positionals().isEmpty()) {
            throw new CliArgs.CliUsageException("Expected at least 1 <file> argument for 'query'");
        }

        List<Path> files = new ArrayList<>(parsed.positionals().size());
        for (String raw : parsed.positionals()) {
            files.add(CliOutput.requireExistingFile(raw));
        }

        String whereExpr = parsed.get("--where");
        List<String> compactFilters = parsed.getAll("--filter");
        List<String> selectPaths = parsed.getCsvList("--select");
        long limit = parsed.getLong("--limit", 0);
        long offset = parsed.getLong("--offset", 0);
        boolean countOnly = parsed.hasFlag("--count-only");
        String format = parsed.getOrDefault("jsonl", "--format").toLowerCase(Locale.ROOT);
        String delimiterStr = parsed.getOrDefault(",", "--delimiter");
        char delimiter = delimiterStr.equals("\\t") ? '\t' : delimiterStr.charAt(0);
        String outputOpt = parsed.get("--output");
        Path outputPath = outputOpt != null ? Path.of(outputOpt).toAbsolutePath().normalize() : null;

        if (limit < 0) throw new CliArgs.CliUsageException("--limit must be >= 0");
        if (offset < 0) throw new CliArgs.CliUsageException("--offset must be >= 0");
        if (!List.of("jsonl", "json", "csv", "table").contains(format)) {
            throw new CliArgs.CliUsageException("Unsupported --format for query: " + format + " (expected jsonl|json|csv|table)");
        }

        List<FilterGroup> groups = CliOutput.buildFilterGroups(whereExpr, compactFilters);

        // Validate filter and select paths upfront against every file's schema
        for (Path file : files) {
            AvroFileInfo info = fileService.readFileInfo(file);
            Schema schema = info.schema();
            try {
                FilterPathValidator.validate(schema, groups);
                validateSelectPaths(schema, selectPaths);
            } catch (InvalidFilterException ex) {
                CliOutput.printInvalidFilter(ex, schema, err);
                return 2;
            }
        }

        if (countOnly) {
            long totalMatched = streamMatches(files, groups, 0, 0, selectPaths, fileService, _ -> {});
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("files", files.stream().map(Path::toString).toList());
            summary.put("matched", totalMatched);
            out.println(JsonSerializer.toJsonSafe(summary));
            return 0;
        }

        if (outputPath != null) {
            final long[] matchedCount = {0};
            AtomicFileWriter.write(outputPath, tmp -> {
                try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                    matchedCount[0] = writeFormatted(files, groups, offset, limit, selectPaths, format, delimiter, fileService, writer);
                } catch (Exception e) {
                    if (e instanceof IOException ioEx) throw ioEx;
                    throw new IOException("Query write failed", e);
                }
            });
            Map<String, Object> receipt = new LinkedHashMap<>();
            receipt.put("output", outputPath.toString());
            receipt.put("format", format);
            receipt.put("matched", matchedCount[0]);
            out.println(JsonSerializer.toJsonSafe(receipt));
            return 0;
        }

        BufferedWriter stdoutWriter = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        writeFormatted(files, groups, offset, limit, selectPaths, format, delimiter, fileService, stdoutWriter);
        stdoutWriter.flush();
        return 0;
    }

    private static long writeFormatted(List<Path> files,
                                       List<FilterGroup> groups,
                                       long offset,
                                       long limit,
                                       List<String> selectPaths,
                                       String format,
                                       char delimiter,
                                       AvroFileService fileService,
                                       Writer writer) throws Exception {
        return switch (format) {
            case "jsonl" -> streamMatches(files, groups, offset, limit, selectPaths, fileService, row -> {
                try {
                    writer.write(JsonSerializer.toCompactJson(row));
                    writer.write('\n');
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            case "json" -> {
                try (JsonSerializer.JsonArrayStreamWriter arrayWriter = JsonSerializer.openJsonArrayWriter(writer, true)) {
                    long count = streamMatches(files, groups, offset, limit, selectPaths, fileService, row -> {
                        try {
                            arrayWriter.writeElement(row);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
                    arrayWriter.close();
                    writer.write('\n');
                    yield count;
                } catch (UncheckedIOException e) {
                    throw e.getCause();
                }
            }
            case "table" -> {
                List<Map<String, Object>> collected = new ArrayList<>();
                long count = streamMatches(files, groups, offset, limit, selectPaths, fileService, collected::add);
                ByteArrayPrintStreamAdapter bufOut = new ByteArrayPrintStreamAdapter(writer);
                CliOutput.printMapRowsAsTable(collected, selectPaths, bufOut.asPrintStream());
                bufOut.flush();
                yield count;
            }
            case "csv" -> {
                ExportService exportService = new ExportServiceImpl();
                FilterPredicateFactory predicateFactory = new FilterPredicateFactory();
                RecordProviderFactory factory = () -> new MultiFileRecordProvider(files, groups, offset, limit, selectPaths, predicateFactory);
                yield exportService.exportToCsvStreaming(writer, factory, new FlatteningConfig(true, true), delimiter, null);
            }
            default -> throw new IllegalArgumentException("Unsupported format: " + format);
        };
    }

    private static long streamMatches(List<Path> files,
                                      List<FilterGroup> groups,
                                      long offset,
                                      long limit,
                                      List<String> selectPaths,
                                      AvroFileService fileService,
                                      java.util.function.Consumer<Map<String, Object>> consumer) throws Exception {
        final long[] matchedBeforeOffset = {0};
        final long[] emitted = {0};

        for (Path file : files) {
            if (limit > 0 && emitted[0] >= limit) {
                break;
            }
            fileService.streamQuery(file, groups, 0, 0, null, row -> {
                if (limit > 0 && emitted[0] >= limit) {
                    return;
                }
                if (matchedBeforeOffset[0] < offset) {
                    matchedBeforeOffset[0]++;
                    return;
                }
                Map<String, Object> projected = FieldProjector.project(row, selectPaths);
                consumer.accept(projected);
                emitted[0]++;
            }, SearchControl.noop());
        }
        return emitted[0];
    }

    private static void validateSelectPaths(Schema schema, List<String> selectPaths) {
        if (selectPaths == null || selectPaths.isEmpty()) return;
        List<String> invalid = new ArrayList<>();
        for (String path : selectPaths) {
            if (!FilterPathValidator.isValidPath(schema, path)) {
                invalid.add(path);
            }
        }
        if (!invalid.isEmpty()) {
            throw new InvalidFilterException(invalid);
        }
    }

    private static final class MultiFileRecordProvider implements RecordProvider {
        private final Iterator<Path> fileIterator;
        private final List<FilterGroup> groups;
        private final long offset;
        private final long limit;
        private final List<String> selectPaths;
        private final FilterPredicateFactory predicateFactory;

        private AvroRecordProvider currentProvider;
        private long seenMatches = 0;
        private long emitted = 0;
        private Map<String, Object> nextProjected;

        MultiFileRecordProvider(List<Path> files,
                                List<FilterGroup> groups,
                                long offset,
                                long limit,
                                List<String> selectPaths,
                                FilterPredicateFactory predicateFactory) throws IOException {
            this.fileIterator = files.iterator();
            this.groups = groups;
            this.offset = offset;
            this.limit = limit;
            this.selectPaths = selectPaths;
            this.predicateFactory = predicateFactory;
            advance();
        }

        private void advance() throws IOException {
            nextProjected = null;
            if (limit > 0 && emitted >= limit) {
                closeCurrent();
                return;
            }
            while (true) {
                if (currentProvider == null || !currentProvider.hasNext()) {
                    closeCurrent();
                    if (!fileIterator.hasNext()) {
                        return;
                    }
                    currentProvider = new AvroRecordProvider(fileIterator.next(), groups, predicateFactory);
                    continue;
                }
                Map<String, Object> raw = currentProvider.nextRecordMap();
                if (seenMatches < offset) {
                    seenMatches++;
                    continue;
                }
                nextProjected = FieldProjector.project(raw, selectPaths);
                return;
            }
        }

        @Override
        public boolean hasNext() {
            return nextProjected != null;
        }

        @Override
        public String nextJsonRecord() throws IOException {
            return JsonSerializer.toCompactJson(nextRecordMap());
        }

        @Override
        public Map<String, Object> nextRecordMap() throws IOException {
            if (!hasNext()) {
                throw new NoSuchElementException("No more records available");
            }
            Map<String, Object> current = nextProjected;
            emitted++;
            advance();
            return current;
        }

        @Override
        public Map<String, String> nextFlattenedRecord(FlatteningConfig config) throws IOException {
            return StructuralFlatteningEngine.flattenMap(nextRecordMap(), config);
        }

        private void closeCurrent() throws IOException {
            if (currentProvider != null) {
                currentProvider.close();
                currentProvider = null;
            }
        }

        @Override
        public void close() throws IOException {
            closeCurrent();
        }
    }

    private static final class ByteArrayPrintStreamAdapter {
        private final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        private final PrintStream ps = new PrintStream(baos, true, StandardCharsets.UTF_8);
        private final Writer target;

        ByteArrayPrintStreamAdapter(Writer target) {
            this.target = target;
        }

        PrintStream asPrintStream() {
            return ps;
        }

        void flush() throws IOException {
            ps.flush();
            target.write(baos.toString(StandardCharsets.UTF_8));
        }
    }
}
