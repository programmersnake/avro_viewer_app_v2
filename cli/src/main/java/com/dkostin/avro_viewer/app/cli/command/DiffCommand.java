package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DiffCommand {

    private DiffCommand() {}

    public static int execute(String[] args, AnalyticsService analyticsService, PrintStream out) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--format", "--help", "-h");
        if (parsed.positionals().size() != 2) {
            throw new CliArgs.CliUsageException("Expected exactly 2 <fileA> <fileB> arguments for 'diff'");
        }

        Path fileA = CliOutput.requireExistingFile(parsed.positional(0, "fileA"));
        Path fileB = CliOutput.requireExistingFile(parsed.positional(1, "fileB"));
        String format = parsed.getOrDefault("json", "--format").toLowerCase(Locale.ROOT);

        if (!List.of("json", "text").contains(format)) {
            throw new CliArgs.CliUsageException("Unsupported --format for diff: " + format + " (expected json|text)");
        }

        AnalyticsService.DiffReport report = analyticsService.diff(fileA, fileB);

        if (format.equals("json")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("left", summarizeSide(report.leftInfo().path().toString(), report.leftInfo().codec(),
                    report.leftInfo().sizeBytes(), report.leftRecordCount(), report.leftInfo().schema().getFullName()));
            payload.put("right", summarizeSide(report.rightInfo().path().toString(), report.rightInfo().codec(),
                    report.rightInfo().sizeBytes(), report.rightRecordCount(), report.rightInfo().schema().getFullName()));
            payload.put("recordCountDelta", report.rightRecordCount() - report.leftRecordCount());
            payload.put("schemaIdentical", report.schemaDiffs().isEmpty());
            payload.put("schemaDiffs", report.schemaDiffs());
            out.println(JsonSerializer.toJsonSafe(payload));
        } else {
            out.println("Left:   " + report.leftInfo().fileName() + " | "
                    + PresentationFormatter.formatCount(report.leftRecordCount()) + " records | codec " + report.leftInfo().codec());
            out.println("Right:  " + report.rightInfo().fileName() + " | "
                    + PresentationFormatter.formatCount(report.rightRecordCount()) + " records | codec " + report.rightInfo().codec());
            out.println("Delta:  " + (report.rightRecordCount() - report.leftRecordCount()) + " records");
            if (report.schemaDiffs().isEmpty()) {
                out.println("Schema: identical");
            } else {
                out.println("Schema differences (" + report.schemaDiffs().size() + "):");
                for (AnalyticsService.FieldDiff d : report.schemaDiffs()) {
                    switch (d.changeKind()) {
                        case "ADDED" -> out.println("  + " + d.path() + " : " + d.rightType());
                        case "REMOVED" -> out.println("  - " + d.path() + " : " + d.leftType());
                        default -> out.println("  ~ " + d.path() + " : " + d.leftType() + " -> " + d.rightType());
                    }
                }
            }
        }
        return 0;
    }

    private static Map<String, Object> summarizeSide(String path, String codec, long sizeBytes, long records, String schemaName) {
        Map<String, Object> side = new LinkedHashMap<>();
        side.put("file", path);
        side.put("codec", codec);
        side.put("sizeBytes", sizeBytes);
        side.put("recordCount", records);
        side.put("schemaName", schemaName);
        return side;
    }
}
