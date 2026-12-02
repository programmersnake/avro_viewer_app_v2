package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class InfoCommand {

    private InfoCommand() {}

    public static int execute(String[] args, AvroFileService fileService, PrintStream out) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--format", "--no-count", "--help", "-h");
        if (parsed.positionals().size() != 1) {
            throw new CliArgs.CliUsageException("Expected exactly 1 <file> argument for 'info'");
        }

        Path file = CliOutput.requireExistingFile(parsed.positional(0, "file"));
        String format = parsed.getOrDefault("json", "--format").toLowerCase(Locale.ROOT);
        boolean noCount = parsed.hasFlag("--no-count");

        AvroFileInfo info = fileService.readFileInfo(file);
        Long recordCount = noCount ? null : fileService.countRecords(file);
        List<SchemaNode> paths = SchemaCatalog.paths(info.schema());
        SchemaNode tree = SchemaCatalog.tree(info.schema());
        int topLevelFields = tree != null ? tree.children().size() : 0;
        int maxDepth = paths.stream().mapToInt(SchemaNode::depth).max().orElse(0);

        switch (format) {
            case "json" -> {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("file", info.path().toString());
                payload.put("fileName", info.fileName());
                payload.put("sizeBytes", info.sizeBytes());
                payload.put("sizeFormatted", info.formattedSize());
                payload.put("codec", info.codec());
                payload.put("lastModified", info.lastModified() != null ? info.lastModified().toInstant().toString() : null);
                payload.put("recordCount", recordCount);

                Map<String, Object> schemaSummary = new LinkedHashMap<>();
                schemaSummary.put("name", info.schema().getName());
                schemaSummary.put("fullName", info.schema().getFullName());
                schemaSummary.put("topLevelFields", topLevelFields);
                schemaSummary.put("totalPaths", paths.size());
                schemaSummary.put("maxDepth", maxDepth);
                payload.put("schema", schemaSummary);
                payload.put("metadata", info.metadata());

                out.println(JsonSerializer.toJsonSafe(payload));
            }
            case "text" -> {
                out.println("File:     " + info.fileName() + " (" + info.path() + ")");
                out.println("Size:     " + info.formattedSize());
                out.println("Codec:    " + info.codec());
                out.println("Records:  " + (recordCount == null ? "(skipped)" : PresentationFormatter.formatCount(recordCount)));
                out.println("Modified: " + (info.lastModified() != null ? info.lastModified().toInstant() : "—"));
                out.println("Schema:   " + info.schema().getFullName()
                        + " (" + topLevelFields + " top-level, " + paths.size() + " paths, max depth " + maxDepth + ")");
                if (!info.metadata().isEmpty()) {
                    out.println("Metadata:");
                    info.metadata().forEach((k, v) -> out.println("  " + k + " = " + (k.equals("avro.schema") ? "<schema>" : v)));
                }
            }
            default -> throw new CliArgs.CliUsageException("Unsupported --format for info: " + format + " (expected json|text)");
        }
        return 0;
    }
}
