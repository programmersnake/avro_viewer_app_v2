package com.dkostin.avro_viewer.app.cli;

import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CliE2ETest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    private record ExecResult(int exitCode, String stdout, String stderr) {}

    private static ExecResult exec(String... args) {
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = CliMain.run(
                args,
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8)
        );
        return new ExecResult(
                code,
                outBuf.toString(StandardCharsets.UTF_8),
                errBuf.toString(StandardCharsets.UTF_8)
        );
    }

    @Test
    void guideHelpAndVersionWorkWithZeroExitCode() {
        ExecResult help = exec("--help");
        assertEquals(0, help.exitCode());
        assertTrue(help.stdout().contains("avroviewer"));
        assertTrue(help.stderr().isEmpty());

        ExecResult version = exec("--version");
        assertEquals(0, version.exitCode());
        assertTrue(version.stdout().startsWith("avroviewer "));

        ExecResult guideMd = exec("guide");
        assertEquals(0, guideMd.exitCode());
        assertTrue(guideMd.stdout().contains("Recommended Agent Workflow"));

        ExecResult guideJson = exec("guide", "--format", "json");
        assertEquals(0, guideJson.exitCode());
        JsonNode node = MAPPER.readTree(guideJson.stdout());
        assertTrue(node.has("commands"));
        assertTrue(node.has("where_grammar"));
    }

    @Test
    void infoSchemaSampleStatsDistinctAndDiffWorkEndToEnd(@TempDir Path tempDir) {
        Schema schemaA = buildSensorSchema(false);
        Schema schemaB = buildSensorSchema(true);
        Path fileA = tempDir.resolve("sensors_a.avro");
        Path fileB = tempDir.resolve("sensors_b.avro");

        writeSensorFile(fileA, schemaA, 15, "north");
        writeSensorFile(fileB, schemaB, 6, "south");

        // info
        ExecResult infoRes = exec("info", fileA.toString());
        assertEquals(0, infoRes.exitCode());
        assertTrue(infoRes.stderr().isEmpty());
        JsonNode infoJson = MAPPER.readTree(infoRes.stdout());
        assertEquals(15, infoJson.get("recordCount").asInt());
        assertEquals("SensorEvent", infoJson.get("schema").get("name").asString());

        // schema --format paths
        ExecResult schemaPaths = exec("schema", fileA.toString(), "--format", "paths", "--filter", "env");
        assertEquals(0, schemaPaths.exitCode());
        JsonNode schemaJson = MAPPER.readTree(schemaPaths.stdout());
        assertTrue(schemaJson.get("fieldCount").asInt() >= 1);

        // schema --format tree
        ExecResult schemaTree = exec("schema", fileA.toString(), "--format", "tree");
        assertEquals(0, schemaTree.exitCode());
        assertTrue(schemaTree.stdout().contains("SensorEvent"));

        // sample --random --seed --select
        ExecResult sampleRes = exec("sample", fileA.toString(), "-n", "4", "--random", "--seed", "42", "--select", "id,meta.env", "--format", "json");
        assertEquals(0, sampleRes.exitCode());
        JsonNode sampleJson = MAPPER.readTree(sampleRes.stdout());
        assertEquals(4, sampleJson.size());
        assertEquals(2, sampleJson.get(0).size());

        // stats
        ExecResult statsRes = exec("stats", fileA.toString(), "--fields", "id,reading,note");
        assertEquals(0, statsRes.exitCode());
        JsonNode statsJson = MAPPER.readTree(statsRes.stdout());
        assertEquals(15, statsJson.get("scannedRecords").asInt());
        assertEquals(3, statsJson.get("fields").size());
        assertEquals("id", statsJson.get("fields").get(0).get("path").asString());
        assertEquals(15, statsJson.get("fields").get(0).get("nonNullCount").asInt());

        // distinct with --where
        ExecResult distinctRes = exec("distinct", fileA.toString(), "--field", "meta.env", "--where", "id >= 0 OR id > 4", "--top", "5");
        assertEquals(2, distinctRes.exitCode(), "'>=' is unsupported and must return usage error 2");

        ExecResult distinctValid = exec("distinct", fileA.toString(), "--field", "meta.env", "--where", "id > 4", "--top", "5");
        assertEquals(0, distinctValid.exitCode());
        JsonNode distJson = MAPPER.readTree(distinctValid.stdout());
        assertEquals(10, distJson.get("matchedRecords").asInt());
        assertFalse(distJson.get("distinctCapped").asBoolean());
        assertTrue(distJson.get("values").get(0).has("value"));
        assertTrue(distJson.get("values").get(0).has("count"));

        // diff
        ExecResult diffRes = exec("diff", fileA.toString(), fileB.toString());
        assertEquals(0, diffRes.exitCode());
        JsonNode diffJson = MAPPER.readTree(diffRes.stdout());
        assertEquals(-9, diffJson.get("recordCountDelta").asInt());
        assertFalse(diffJson.get("schemaIdentical").asBoolean());
        assertTrue(diffJson.get("schemaDiffs").size() >= 1);
        assertTrue(diffJson.get("schemaDiffs").get(0).has("changeKind"));
    }

    @Test
    void querySupportsMultiFileWhereSelectCsvAndOutput(@TempDir Path tempDir) throws IOException {
        Schema schema = buildSensorSchema(false);
        Path file1 = tempDir.resolve("part1.avro");
        Path file2 = tempDir.resolve("part2.avro");
        writeSensorFile(file1, schema, 10, "north");
        writeSensorFile(file2, schema, 10, "south");

        // jsonl query across 2 files
        ExecResult queryJsonl = exec(
                "query", file1.toString(), file2.toString(),
                "--where", "(region = north OR region = south) AND id < 3 AND meta.env = prod",
                "--select", "id,region,meta.env",
                "--limit", "3"
        );
        assertEquals(0, queryJsonl.exitCode(), queryJsonl.stderr());
        List<String> lines = queryJsonl.stdout().lines().filter(l -> !l.isBlank()).toList();
        assertEquals(3, lines.size());
        for (String line : lines) {
            JsonNode row = MAPPER.readTree(line);
            assertEquals("prod", row.get("meta.env").asString());
        }

        // count-only
        ExecResult countRes = exec("query", file1.toString(), file2.toString(), "--where", "region = north", "--count-only");
        assertEquals(0, countRes.exitCode());
        assertEquals(10, MAPPER.readTree(countRes.stdout()).get("matched").asInt());

        // csv output to file
        Path outCsv = tempDir.resolve("out.csv");
        ExecResult csvRes = exec(
                "query", file1.toString(),
                "--filter", "id:lt:4",
                "--select", "id,region",
                "--format", "csv",
                "--delimiter", ";",
                "--output", outCsv.toString()
        );
        assertEquals(0, csvRes.exitCode(), csvRes.stderr());
        assertTrue(Files.exists(outCsv));
        List<String> csvLines = Files.readAllLines(outCsv);
        assertEquals(5, csvLines.size());
        assertEquals("id;region", csvLines.getFirst());

        // table output
        ExecResult tableRes = exec("query", file1.toString(), "--limit", "2", "--format", "table", "--select", "id,region");
        assertEquals(0, tableRes.exitCode());
        assertTrue(tableRes.stdout().contains("| id | region |"));

        // json array output on empty match
        ExecResult emptyJson = exec("query", file1.toString(), "--where", "id > 9999", "--format", "json");
        assertEquals(0, emptyJson.exitCode(), emptyJson.stderr());
        assertEquals("[]", emptyJson.stdout().trim());

        // json array output on multiple rows
        ExecResult multiJson = exec("query", file1.toString(), "--limit", "3", "--select", "id,region", "--format", "json");
        assertEquals(0, multiJson.exitCode(), multiJson.stderr());
        JsonNode multiRoot = MAPPER.readTree(multiJson.stdout());
        assertTrue(multiRoot.isArray());
        assertEquals(3, multiRoot.size());
        assertTrue(multiRoot.get(0).isObject());
        assertEquals(0, multiRoot.get(0).get("id").asInt());
    }

    @Test
    void unknownFieldsSuggestClosestMatchAndReturnExitCodeTwo(@TempDir Path tempDir) throws IOException {
        Schema schema = buildSensorSchema(false);
        Path file = tempDir.resolve("suggest.avro");
        writeSensorFile(file, schema, 3, "east");

        ExecResult badField = exec("query", file.toString(), "--where", "reg = east");
        assertEquals(2, badField.exitCode());
        assertTrue(badField.stdout().isEmpty());
        assertTrue(badField.stderr().contains("Did you mean"));
        assertTrue(badField.stderr().contains("region"));

        ExecResult missingFile = exec("info", tempDir.resolve("does_not_exist.avro").toString());
        assertEquals(2, missingFile.exitCode());

        ExecResult unknownCmd = exec("bogus");
        assertEquals(2, unknownCmd.exitCode());

        Path corrupt = tempDir.resolve("corrupt.avro");
        Files.writeString(corrupt, "not an avro file");
        ExecResult corruptRes = exec("info", corrupt.toString());
        assertEquals(1, corruptRes.exitCode());
    }

    private static Schema buildSensorSchema(boolean includeFirmware) {
        Schema metaSchema = SchemaBuilder.record("Meta").fields()
                .requiredString("env")
                .endRecord();

        var builder = SchemaBuilder.record("SensorEvent").fields()
                .requiredInt("id")
                .requiredString("region")
                .name("meta").type(metaSchema).noDefault()
                .requiredDouble("reading");

        if (!includeFirmware) {
            return builder.optionalString("note").endRecord();
        }
        return builder.requiredString("firmware").endRecord();
    }

    private static void writeSensorFile(Path path, Schema schema, int count, String region) {
        Schema metaSchema = schema.getField("meta").schema();
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, path.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord meta = new GenericData.Record(metaSchema);
                meta.put("env", i % 2 == 0 ? "prod" : "stage");

                GenericRecord rec = new GenericData.Record(schema);
                rec.put("id", i);
                rec.put("region", region);
                rec.put("meta", meta);
                rec.put("reading", i * 1.25);
                if (schema.getField("note") != null) {
                    rec.put("note", i % 2 == 0 ? "ok" : null);
                }
                if (schema.getField("firmware") != null) {
                    rec.put("firmware", "v3.0");
                }
                writer.append(rec);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
