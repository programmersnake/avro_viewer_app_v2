# Avro Viewer

A fast, lightweight desktop viewer and headless AI-friendly CLI for inspecting, filtering, profiling, and exporting `.avro` files.

---

## Features

- **Minimalist JavaFX UI** with Light / Dark themes, drag-and-drop file loading, collapsible filter bar, row numbering, and right-click cell inspection / quick-filtering
- **Sequential progressive streaming** — large Avro files stream batches directly into the table without freezing the UI, with instant cancellation when switching files or stopping searches
- **Clean filter reset** — opening a new `.avro` file automatically resets filters and updates schema autocomplete suggestions
- **Boolean filter builder** (AND within groups, OR between groups, nested dot-paths, unions, arrays, maps, logical decimals)
- **Headless AI-First CLI (`avroviewer`)** — zero-GUI standalone executable jar emitting pure JSON / JSONL / CSV / ASCII tables to `stdout` and diagnostics to `stderr`
- **Export** visible rows or all matching records to JSON or flattened CSV (with preview)

---

## Architecture

Multi-module Maven project targeting **Java 25**:

- `core` (`avro-viewer-app-core`) — pure Avro engine (block scanner, sequential streaming reader, filter parser & predicate compiler, analytics, CSV/JSON exporters; zero JavaFX dependencies)
- `cli` (`avro-viewer-app-cli`) — headless CLI & shaded uber-jar (`cli/target/avro-viewer-cli.jar`)
- `gui` (`avro-viewer-app-gui`) — minimalist modular JavaFX UI & dual-mode launcher

---

## Quick Start

### Build & Run Tests
```bash
mvn -B clean verify
```

### Run the Desktop GUI
```bash
mvn -pl gui javafx:run
```

**Keyboard Shortcuts:**
- `Shortcut+O` — Open `.avro` file (or drag & drop onto window)
- `F5` — Reload current file
- `Shortcut+I` — File Info, Schema & Field Rules
- `Shortcut+F` — Expand Filter Bar
- `Enter` (in filter value) — Apply filters

---

## CLI Mode (for Scripts & AI Agents)

After `mvn -B package`, use `./avroviewer` (or `java -jar cli/target/avro-viewer-cli.jar`):

```bash
# Print the AI-agent playbook and expression grammar
./avroviewer guide

# Fast file metadata, codec, record count, and schema summary
./avroviewer info data.avro

# Compact dot-paths, types, nullability, and constraints
./avroviewer schema data.avro --format paths

# Inspect sample records as JSONL
./avroviewer sample data.avro -n 5

# Column null counts, cardinality, min/max
./avroviewer stats data.avro

# Top value distribution for a field
./avroviewer distinct data.avro --field region --top 10

# Stream filtered & projected records (JSONL / JSON / CSV / table)
./avroviewer query data.avro \
  --where "(region = north OR region = east) AND metric > 10" \
  --select id,region,metric \
  --limit 50

# Compare two Avro files and schema changes
./avroviewer diff old.avro new.avro
```

Exit codes: `0` = success, `1` = runtime/I/O error, `2` = invalid usage or unknown schema field (with suggestions).

---

## License

MIT License — see [LICENSE](LICENSE).
