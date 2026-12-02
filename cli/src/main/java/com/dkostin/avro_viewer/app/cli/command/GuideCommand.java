package com.dkostin.avro_viewer.app.cli.command;

import com.dkostin.avro_viewer.app.cli.util.CliArgs;
import com.dkostin.avro_viewer.app.util.AppVersion;
import com.dkostin.avro_viewer.app.util.JsonSerializer;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class GuideCommand {

    private GuideCommand() {}

    public static int execute(String[] args, PrintStream out) {
        CliArgs parsed = CliArgs.parse(args, 1);
        parsed.requireNoUnknownFlags("--format", "--help", "-h");
        String format = parsed.getOrDefault("markdown", "--format").toLowerCase(Locale.ROOT);

        switch (format) {
            case "json" -> out.println(JsonSerializer.toJsonSafe(buildJsonGuide()));
            case "markdown", "md", "text" -> out.println(buildMarkdownGuide());
            default -> throw new CliArgs.CliUsageException("Unsupported --format for guide: " + format + " (expected markdown|json)");
        }
        return 0;
    }

    private static Map<String, Object> buildJsonGuide() {
        Map<String, Object> guide = new LinkedHashMap<>();
        guide.put("tool", "avroviewer");
        guide.put("version", AppVersion.get());
        guide.put("recommended_ai_workflow", List.of(
                "1. avroviewer info <file>                     # Fast metadata, codec, row count, schema name",
                "2. avroviewer schema <file> --format paths    # Compact dot-paths, types, nullability, constraints",
                "3. avroviewer sample <file> -n 5              # Inspect representative records (JSONL)",
                "4. avroviewer stats <file> --fields a,b       # Null rates, cardinality, min/max",
                "5. avroviewer distinct <file> --field status  # Top value distribution",
                "6. avroviewer query <file> --where \"...\" --select a,b --limit 50"
        ));
        guide.put("commands", Map.of(
                "guide", "Print this AI-agent reference (--format markdown|json)",
                "info", "File size, codec, record count, metadata (--format json|text, --no-count)",
                "schema", "Schema paths, raw AVSC, or tree (--format paths|json|tree, --filter <substr>)",
                "query", "Filter & project records sequentially (--where, --filter, --select, --limit, --offset, --count-only, --format jsonl|json|csv|table, --output)",
                "sample", "Head or reservoir sample (-n <count>, --random, --seed, --select, --format jsonl|json|table)",
                "stats", "Per-field null counts, distinct count, min/max (--fields, --limit-scan, --format json|table)",
                "distinct", "Top value frequencies (--field <path>, --where, --top, --format json|table)",
                "diff", "Compare two Avro files and schema changes (--format json|text)"
        ));
        guide.put("where_grammar", Map.of(
                "boolean_ops", List.of("AND", "&&", "OR", "||", "( ... )"),
                "comparison_ops", List.of("=", "==", "!=", "<>", ">", "<", "contains", "~", "starts_with", "^=", "ends_with", "$=", "in (v1, v2)", "is null", "is not null", "size = N", "size > N", "size < N"),
                "wildcard", "* matches across all fields in a record",
                "examples", List.of(
                        "status = active AND metric > 10.5",
                        "(region = eu OR region = us) AND tags contains beta",
                        "address.city starts_with Ber AND notes is not null",
                        "items size > 2 AND * contains error"
                )
        ));
        guide.put("exit_codes", Map.of("0", "Success", "1", "I/O or runtime error", "2", "Invalid arguments, syntax error, or unknown schema field"));
        return guide;
    }

    private static String buildMarkdownGuide() {
        return """
                # Avro Viewer CLI — AI Agent Playbook (v%s)

                Token-efficient, streaming Avro inspection on `stdout` (logs/errors isolated to `stderr`).

                ## Recommended Agent Workflow
                1. `avroviewer info data.avro` — size, codec, record count, schema summary.
                2. `avroviewer schema data.avro --format paths` — exact dot-paths, types, nullability, defaults.
                3. `avroviewer sample data.avro -n 5` — inspect real values as compact JSONL.
                4. `avroviewer stats data.avro` / `avroviewer distinct data.avro --field <path>` — profile nulls & cardinality.
                5. `avroviewer query data.avro --where "<expr>" --select f1,f2 --limit 50` — extract targeted rows.

                ## Commands
                - `guide [--format markdown|json]`
                - `info <file> [--format json|text] [--no-count]`
                - `schema <file> [--format paths|json|tree] [--filter <substr>]`
                - `query <file...> [--where <expr>] [--filter <field:op:val>] [--select <f1,f2>] [--limit <N>] [--offset <N>] [--count-only] [--format jsonl|json|csv|table] [--delimiter <c>] [--output <path>]`
                - `sample <file> [-n 10] [--random] [--seed <N>] [--select <f1,f2>] [--format jsonl|json|table]`
                - `stats <file> [--fields <f1,f2>] [--limit-scan <N>] [--format json|table]`
                - `distinct <file> --field <path> [--where <expr>] [--top 20] [--format json|table]`
                - `diff <fileA> <fileB> [--format json|text]`

                ## `--where` Expression Grammar
                - Boolean logic: `AND` (`&&`), `OR` (`||`), parentheses `(...)`
                - Operators: `=`, `==`, `!=`, `<>`, `>`, `<`, `contains` (`~`), `starts_with` (`^=`), `ends_with` (`$=`), `in (a, b)`, `is null`, `is not null`, `size = N`, `size > N`, `size < N`
                - Dot-paths: `nested.field`, `mapField.key`, `arrayField.child`, `arrayField.0.child`, or `*` (all fields)
                - Examples:
                  `status = ACTIVE AND score > 0.8`
                  `(region = north OR region = east) AND details.tag in (v1, v2)`

                ## Exit Codes
                - `0`: Success
                - `1`: I/O or runtime error
                - `2`: Usage error, malformed filter expression, or unknown schema field (with suggestions)
                """.formatted(AppVersion.get()).stripTrailing();
    }
}
