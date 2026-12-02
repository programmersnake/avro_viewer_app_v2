package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.domain.model.InvalidFilterException;
import com.dkostin.avro_viewer.app.service.api.AnalyticsService;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SampleCommand {

    private SampleCommand() {}

    public static int execute(String[] args,
                              AvroFileService fileService,
                              AnalyticsService analyticsService,
                              PrintStream out,
                              PrintStream err) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--count", "-n", "--random", "--seed", "--select", "--format", "--help", "-h");
        if (parsed.positionals().size() != 1) {
            throw new CliArgs.CliUsageException("Expected exactly 1 <file> argument for 'sample'");
        }

        Path file = CliOutput.requireExistingFile(parsed.positional(0, "file"));
        int count = parsed.getInt("--count", "-n", 10);
        boolean random = parsed.hasFlag("--random");
        Long seed = parsed.getNullableLong("--seed");
        List<String> selectPaths = parsed.getCsvList("--select");
        String format = parsed.getOrDefault("jsonl", "--format").toLowerCase(Locale.ROOT);

        if (count <= 0) {
            throw new CliArgs.CliUsageException("Sample count (-n/--count) must be > 0");
        }
        if (!List.of("jsonl", "json", "table").contains(format)) {
            throw new CliArgs.CliUsageException("Unsupported --format for sample: " + format + " (expected jsonl|json|table)");
        }

        AnalyticsService.SampleReport report;
        try {
            report = analyticsService.sample(file, count, random, seed, selectPaths);
        } catch (InvalidFilterException ex) {
            CliOutput.printInvalidFilter(ex, fileService.readFileInfo(file).schema(), err);
            return 2;
        }

        switch (format) {
            case "jsonl" -> {
                for (Map<String, Object> row : report.records()) {
                    out.println(JsonSerializer.toCompactJson(row));
                }
            }
            case "json" -> out.println(JsonSerializer.toJsonSafe(report.records()));
            case "table" -> CliOutput.printMapRowsAsTable(report.records(), selectPaths, out);
            default -> throw new CliArgs.CliUsageException("Unsupported --format: " + format);
        }
        return 0;
    }
}
