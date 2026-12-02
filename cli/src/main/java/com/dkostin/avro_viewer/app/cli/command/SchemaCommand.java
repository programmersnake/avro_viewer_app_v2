package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.cli.util.CliOutput;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.FieldRule;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.service.api.AvroFileService;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.schema.FieldSuggestionMatcher;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;
import org.apache.avro.SchemaFormatter;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SchemaCommand {

    private SchemaCommand() {}

    public static int execute(String[] args, AvroFileService fileService, PrintStream out) throws Exception {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--format", "--filter", "--raw", "--help", "-h");
        if (parsed.positionals().size() != 1) {
            throw new CliArgs.CliUsageException("Expected exactly 1 <file> argument for 'schema'");
        }

        Path file = CliOutput.requireExistingFile(parsed.positional(0, "file"));
        String format = parsed.hasFlag("--raw") ? "json" : parsed.getOrDefault("paths", "--format").toLowerCase(Locale.ROOT);
        String filterQuery = parsed.get("--filter");

        AvroFileInfo info = fileService.readFileInfo(file);

        switch (format) {
            case "json", "avsc" -> out.println(SchemaFormatter.format("json/pretty", info.schema()));
            case "paths" -> {
                List<SchemaNode> nodes = SchemaCatalog.paths(info.schema());
                List<Map<String, Object>> outNodes = new ArrayList<>();
                for (SchemaNode n : nodes) {
                    if (filterQuery != null && !filterQuery.isBlank()
                            && !FieldSuggestionMatcher.matches(filterQuery, n.path(), false)) {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("path", n.path());
                    item.put("type", n.typeDisplay());
                    item.put("kind", n.kind().name());
                    item.put("nullable", n.nullable());
                    item.put("depth", n.depth());
                    if (n.defaultValue() != null) {
                        item.put("default", n.defaultValue());
                    }
                    if (n.doc() != null && !n.doc().isBlank()) {
                        item.put("doc", n.doc());
                    }
                    if (!n.rules().isEmpty()) {
                        Map<String, String> rules = new LinkedHashMap<>();
                        for (FieldRule r : n.rules()) {
                            rules.put(r.label(), r.value());
                        }
                        item.put("rules", rules);
                    }
                    outNodes.add(item);
                }
                Map<String, Object> wrapper = new LinkedHashMap<>();
                wrapper.put("schemaName", info.schema().getFullName());
                wrapper.put("fieldCount", outNodes.size());
                wrapper.put("fields", outNodes);
                out.println(JsonSerializer.toJsonSafe(wrapper));
            }
            case "tree" -> {
                SchemaNode root = SchemaCatalog.tree(info.schema());
                if (root != null) {
                    printTree(root, "", true, filterQuery, out);
                }
            }
            default -> throw new CliArgs.CliUsageException("Unsupported --format for schema: " + format + " (expected paths|json|tree)");
        }
        return 0;
    }

    private static void printTree(SchemaNode node, String prefix, boolean isLast, String filterQuery, PrintStream out) {
        if (node.depth() == 0) {
            out.println(node.typeDisplay() + " (" + node.children().size() + " fields)");
        } else {
            boolean matches = filterQuery == null || filterQuery.isBlank()
                    || matchesSubtree(node, filterQuery);
            if (!matches) {
                return;
            }
            String branch = isLast ? "└── " : "├── ";
            String req = node.nullable() ? "nullable" : "required";
            String def = node.defaultValue() != null ? " = " + node.defaultValue() : "";
            out.println(prefix + branch + node.name() + " : " + node.typeDisplay() + " [" + req + def + "]");
        }

        List<SchemaNode> children = node.children();
        for (int i = 0; i < children.size(); i++) {
            String nextPrefix = node.depth() == 0 ? "" : prefix + (isLast ? "    " : "│   ");
            printTree(children.get(i), nextPrefix, i == children.size() - 1, filterQuery, out);
        }
    }

    private static boolean matchesSubtree(SchemaNode node, String query) {
        if (FieldSuggestionMatcher.matches(query, node.path(), false)) {
            return true;
        }
        for (SchemaNode child : node.children()) {
            if (matchesSubtree(child, query)) {
                return true;
            }
        }
        return false;
    }
}
