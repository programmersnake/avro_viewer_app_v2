package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class StatsCommand {

    private StatsCommand() {}

    public static int execute(String[] args,
                              AvroFileService fileService,
                              AnalyticsService analyticsService,
                              PrintStream out,
                              PrintStream err) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--fields", "--limit-scan", "--format", "--help", "-h");
        if (parsed.positionals().size() != 1) {
            throw new CliArgs.CliUsageException("Expected exactly 1 <file> argument for 'stats'");
        }

        Path file = CliOutput.requireExistingFile(parsed.positional(0, "file"));
        List<String> fields = parsed.getCsvList("--fields");
        long limitScan = parsed.getLong("--limit-scan", 0);
        String format = parsed.getOrDefault("json", "--format").toLowerCase(Locale.ROOT);

        if (limitScan < 0) {
            throw new CliArgs.CliUsageException("--limit-scan must be >= 0");
        }
        if (!List.of("json", "table").contains(format)) {
            throw new CliArgs.CliUsageException("Unsupported --format for stats: " + format + " (expected json|table)");
        }

        AnalyticsService.StatsReport report;
        try {
            report = analyticsService.stats(file, fields, limitScan);
        } catch (InvalidFilterException ex) {
            CliOutput.printInvalidFilter(ex, fileService.readFileInfo(file).schema(), err);
            return 2;
        }

        if (format.equals("json")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("file", report.file().toString());
            payload.put("schemaName", report.schema().getFullName());
            payload.put("scannedRecords", report.scannedRecords());
            payload.put("fields", report.fields());
            out.println(JsonSerializer.toJsonSafe(payload));
        } else {
            List<String> headers = List.of("Path", "Type", "Non-Null", "Nulls", "Distinct", "Min", "Max");
            List<List<String>> rows = new ArrayList<>(report.fields().size());
            for (AnalyticsService.FieldStats fs : report.fields()) {
                String distinctStr = fs.distinctCount() + (fs.distinctCapped() ? "+" : "");
                rows.add(List.of(
                        fs.path(),
                        fs.type(),
                        String.valueOf(fs.nonNullCount()),
                        String.valueOf(fs.nullCount()),
                        distinctStr,
                        fs.min() == null ? "—" : fs.min(),
                        fs.max() == null ? "—" : fs.max()
                ));
            }
            CliOutput.printTable(headers, rows, out);
        }
        return 0;
    }
}
