package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DistinctCommand {

    private DistinctCommand() {}

    public static int execute(String[] args,
                              AvroFileService fileService,
                              AnalyticsService analyticsService,
                              PrintStream out,
                              PrintStream err) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--field", "--where", "--filter", "--top", "--format", "--help", "-h");
        if (parsed.positionals().size() != 1) {
            throw new CliArgs.CliUsageException("Expected exactly 1 <file> argument for 'distinct'");
        }

        Path file = CliOutput.requireExistingFile(parsed.positional(0, "file"));
        String fieldPath = parsed.get("--field");
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new CliArgs.CliUsageException("--field <path> is required for 'distinct'");
        }
        String whereExpr = parsed.get("--where");
        List<String> compactFilters = parsed.getAll("--filter");
        int topN = parsed.getInt("--top", 20);
        String format = parsed.getOrDefault("json", "--format").toLowerCase(Locale.ROOT);

        if (topN <= 0) {
            throw new CliArgs.CliUsageException("--top must be > 0");
        }
        if (!List.of("json", "table").contains(format)) {
            throw new CliArgs.CliUsageException("Unsupported --format for distinct: " + format + " (expected json|table)");
        }

        List<FilterGroup> groups = CliOutput.buildFilterGroups(whereExpr, compactFilters);
        AnalyticsService.DistinctReport report;
        try {
            report = analyticsService.distinct(file, fieldPath, groups, topN);
        } catch (InvalidFilterException ex) {
            CliOutput.printInvalidFilter(ex, fileService.readFileInfo(file).schema(), err);
            return 2;
        }

        if (format.equals("json")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("file", report.file().toString());
            payload.put("field", report.fieldPath());
            payload.put("scannedRecords", report.scannedRecords());
            payload.put("matchedRecords", report.matchedRecords());
            payload.put("nonNullValues", report.nonNullValues());
            payload.put("distinctTotal", report.distinctTotal());
            payload.put("distinctCapped", report.distinctCapped());
            payload.put("values", report.topValues());
            out.println(JsonSerializer.toJsonSafe(payload));
        } else {
            List<String> headers = List.of("Value", "Count", "Percent");
            List<List<String>> rows = new ArrayList<>(report.topValues().size());
            for (AnalyticsService.DistinctValue dv : report.topValues()) {
                String valStr = dv.value() == null ? "<null>" : PresentationFormatter.formatValue(dv.value());
                rows.add(List.of(valStr, String.valueOf(dv.count()), dv.percentage() + "%"));
            }
            CliOutput.printTable(headers, rows, out);
            if (report.distinctCapped()) {
                err.println("Note: distinct values capped at " + report.distinctTotal() + "; counts may be incomplete.");
            }
        }
        return 0;
    }
}
