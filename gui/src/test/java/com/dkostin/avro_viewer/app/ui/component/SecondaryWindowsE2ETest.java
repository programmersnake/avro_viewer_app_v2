package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.domain.model.ExportSnapshot;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.ui.Theme;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.file.DataFileWriter;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericDatumWriter;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SecondaryWindowsE2ETest {

    @BeforeAll
    static void initJavaFxToolkit() {
        try {
            CountDownLatch latch = new CountDownLatch(1);
            Platform.startup(latch::countDown);
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (IllegalStateException alreadyStarted) {
            // Toolkit already initialized
        } catch (Throwable t) {
            Assumptions.assumeTrue(false, "JavaFX display unavailable in current environment: " + t.getMessage());
        }
        Platform.setImplicitExit(false);
    }

    @Test
    void fileInfoWindowSupportsFieldsSearchSchemaCompactAndMetadataToggle(@TempDir Path tempDir) throws Exception {
        Schema metaSchema = SchemaBuilder.record("Meta").fields()
                .requiredString("env")
                .requiredString("zone")
                .endRecord();
        Schema statusEnum = SchemaBuilder.enumeration("NodeStatus").symbols("ONLINE", "OFFLINE");
        Schema schema = SchemaBuilder.record("NodeTelemetry").fields()
                .requiredString("deviceId")
                .name("status").type(statusEnum).noDefault()
                .name("meta").type(metaSchema).noDefault()
                .endRecord();

        Path dummyFile = tempDir.resolve("nodes.avro");
        Files.writeString(dummyFile, "placeholder");
        AvroFileInfo info = new AvroFileInfo(
                dummyFile,
                2048L,
                FileTime.from(Instant.parse("2026-10-01T10:00:00Z")),
                "snappy",
                schema,
                Map.of("avro.codec", "snappy", "app.owner", "telemetry-team")
        );

        AtomicReference<String> filteredPath = new AtomicReference<>();
        FileInfoWindow window = supplyOnFx(() -> {
            Stage owner = new Stage();
            Scene ownerScene = new Scene(new StackPane(), 300, 200);
            ownerScene.getStylesheets().setAll(
                    SecondaryWindowsE2ETest.class.getResource(Theme.BASE.getCssPath()).toExternalForm(),
                    SecondaryWindowsE2ETest.class.getResource(Theme.DARK.getCssPath()).toExternalForm()
            );
            owner.setScene(ownerScene);

            FileInfoWindow w = new FileInfoWindow();
            w.show(ownerScene, info, () -> OptionalLong.of(42), () -> 42L, filteredPath::set);
            return w;
        });

        try {
            Scene scene = supplyOnFx(window::getScene);
            assertNotNull(scene);

            ToggleButton fieldsBtn = (ToggleButton) scene.lookup("#fieldsBtn");
            ToggleButton schemaBtn = (ToggleButton) scene.lookup("#schemaBtn");
            ToggleButton metadataBtn = (ToggleButton) scene.lookup("#metadataBtn");
            assertEquals("Fields (5)", supplyOnFx(fieldsBtn::getText));
            assertEquals("Metadata (1)", supplyOnFx(metadataBtn::getText));

            // Mandatory selection guard: clicking already-selected tab keeps it selected
            runOnFx(fieldsBtn::fire);
            assertTrue(supplyOnFx(fieldsBtn::isSelected));

            // Filter fields and check match count
            TextField fieldsFilter = (TextField) scene.lookup("#fieldsFilterField");
            Label fieldsMatch = (Label) scene.lookup("#fieldsMatchCountLabel");
            runOnFx(() -> fieldsFilter.setText("zone"));
            assertEquals("1 / 5", supplyOnFx(fieldsMatch::getText));

            // Select leaf and click "Filter by this"
            runOnFx(() -> {
                @SuppressWarnings("unchecked")
                TreeTableView<com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode> tt =
                        (TreeTableView<com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode>) scene.lookup(".tree-table-view");
                TreeItem<com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode> metaItem = tt.getRoot().getChildren().getFirst();
                TreeItem<com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode> zoneItem = metaItem.getChildren().getFirst();
                tt.getSelectionModel().select(zoneItem);
                ((Button) scene.lookup("#filterByThisBtn")).fire();
            });
            assertEquals("meta.zone", filteredPath.get());

            // Switch to Schema tab: search match counter + compact toggle
            runOnFx(schemaBtn::fire);
            TextField schemaSearch = (TextField) scene.lookup("#schemaSearchField");
            Label schemaMatch = (Label) scene.lookup("#schemaMatchLabel");
            ToggleButton compactToggle = (ToggleButton) scene.lookup("#compactJsonToggle");
            TextArea schemaArea = (TextArea) scene.lookup(".code-area");

            runOnFx(() -> schemaSearch.setText("zone"));
            assertTrue(supplyOnFx(schemaMatch::getText).contains("1 of "));
            assertTrue(supplyOnFx(schemaArea::getText).contains("\n"));

            runOnFx(compactToggle::fire);
            assertFalse(supplyOnFx(schemaArea::getText).contains("\n"));

            // Switch to Metadata tab: toggle system keys
            runOnFx(metadataBtn::fire);
            CheckBox sysKeys = (CheckBox) scene.lookup("#showSystemKeysCheckBox");
            @SuppressWarnings("unchecked")
            TableView<Map.Entry<String, String>> metaTable = (TableView<Map.Entry<String, String>>) scene.lookup(".table-view");
            assertEquals(1, supplyOnFx(() -> metaTable.getItems().size()));

            runOnFx(sysKeys::fire);
            assertEquals(2, supplyOnFx(() -> metaTable.getItems().size()));
        } finally {
            runOnFx(() -> {
                if (window.getScene() != null && window.getScene().getWindow() instanceof Stage st) {
                    st.close();
                }
            });
        }
    }

    @Test
    void exportPreviewDialogSupportsNestedColumnsTreeExplicitApplyAndStreamingExport(@TempDir Path tempDir) throws Exception {
        Schema metaSchema = SchemaBuilder.record("Meta").fields()
                .requiredString("zone")
                .endRecord();
        Schema detailsSchema = SchemaBuilder.record("Details").fields()
                .requiredString("region")
                .endRecord();
        Schema schema = SchemaBuilder.record("SensorRecord").fields()
                .requiredInt("id")
                .name("meta").type(metaSchema).noDefault()
                .name("tags").type().array().items().stringType().noDefault()
                .name("details").type().unionOf().nullType().and().type(detailsSchema).endUnion().nullDefault()
                .endRecord();

        Path avroFile = tempDir.resolve("export_src.avro");
        List<Map<String, Object>> currentRows = new ArrayList<>();
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, avroFile.toFile());
            for (int i = 0; i < 4; i++) {
                GenericRecord meta = new GenericData.Record(metaSchema);
                meta.put("zone", "z-" + i);
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("id", i);
                rec.put("meta", meta);
                rec.put("tags", List.of("alpha", "beta"));
                rec.put("details", null);
                writer.append(rec);

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", i);
                row.put("meta", Map.of("zone", "z-" + i));
                row.put("tags", List.of("alpha", "beta"));
                row.put("details", null);
                currentRows.add(row);
            }
        }

        AppContext ctx = new AppContext();
        ExportSnapshot snapshot = new ExportSnapshot(avroFile, List.of(), false, 0, currentRows, schema);
        ExportPreviewDialog dialog = new ExportPreviewDialog(ctx.exportFacade());
        dialog.setErrorHandler((_, ex) -> fail("Unexpected dialog error: " + ex.getMessage()));

        runOnFx(() -> {
            Stage owner = new Stage();
            Scene ownerScene = new Scene(new StackPane(), 300, 200);
            ownerScene.getStylesheets().setAll(
                    SecondaryWindowsE2ETest.class.getResource(Theme.BASE.getCssPath()).toExternalForm(),
                    SecondaryWindowsE2ETest.class.getResource(Theme.DARK.getCssPath()).toExternalForm()
            );
            owner.setScene(ownerScene);
            dialog.show(ownerScene, snapshot);
        });

        try {
            Scene scene = supplyOnFx(dialog::getScene);
            @SuppressWarnings("unchecked")
            TableView<Map<String, String>> previewTable = (TableView<Map<String, String>>) scene.lookup("#previewTable");
            Button applyPreviewBtn = (Button) scene.lookup("#applyPreviewBtn");
            assertNotNull(applyPreviewBtn);
            assertNull(scene.lookup("#copyCsvBtn"), "Copy CSV button should be removed");
            assertNull(scene.lookup("#columnFilterField"), "Column search box should be removed");

            @SuppressWarnings("unchecked")
            TreeView<ExportPreviewDialog.ColumnNode> colTree =
                    (TreeView<ExportPreviewDialog.ColumnNode>) scene.lookup("#columnSelectionTree");
            assertNotNull(colTree);

            // Wait for initial preview: #, id, meta.zone, tags.0, tags.1, details.region -> 6 columns
            awaitUntil(() -> supplyOnFx(() -> previewTable.getItems().size() == 4 && previewTable.getColumns().size() == 6), 10_000);

            // Verify nested fields (including nullable record details.region) appear hierarchically in column tree
            List<String> initialSelected = supplyOnFx(dialog::getSelectedColumns);
            assertEquals(List.of("id", "meta.zone", "tags.0", "tags.1", "details.region"), initialSelected);
            assertTrue(supplyOnFx(() -> colTree.getRoot().getChildren().stream()
                    .anyMatch(item -> "details".equals(item.getValue().label())
                            && item.getChildren().size() == 1
                            && "region".equals(item.getChildren().getFirst().getValue().label()))));

            // Toggling Isolate Objects immediately updates the column checklist to root fields without rebuilding previewTable
            RadioButton isolateRadio = (RadioButton) scene.lookup("#isolateRadio");
            RadioButton deepRadio = (RadioButton) scene.lookup("#deepRadio");
            runOnFx(isolateRadio::fire);
            awaitUntil(() -> supplyOnFx(() -> List.of("id", "meta", "tags", "details").equals(dialog.getSelectedColumns())), 10_000);
            assertEquals(6, supplyOnFx(() -> previewTable.getColumns().size()), "Toggling flattening must not auto-rebuild previewTable");

            // Toggle back to Deep/Expanded immediately restores nested fields in the column tree
            runOnFx(deepRadio::fire);
            awaitUntil(() -> supplyOnFx(() ->
                    List.of("id", "meta.zone", "tags.0", "tags.1", "details.region").equals(dialog.getSelectedColumns())), 10_000);

            // Unchecking parent group "tags" excludes tags.0 & tags.1, plus excluding details.region, staged until Apply Preview
            ToggleButton rawModeBtn = (ToggleButton) scene.lookup("#rawModeBtn");
            @SuppressWarnings("unchecked")
            ComboBox<String> delimiterCombo = (ComboBox<String>) scene.lookup("#delimiterCombo");
            runOnFx(rawModeBtn::fire);
            TextArea rawCsvArea = supplyOnFx(() -> (TextArea) scene.lookup("#rawCsvArea"));
            assertNotNull(rawCsvArea);
            assertTrue(supplyOnFx(rawCsvArea::getText).contains("id,meta.zone,tags.0,tags.1"));

            runOnFx(() -> {
                delimiterCombo.getSelectionModel().select("Semicolon (;)");
                dialog.setColumnSelected("tags", false);
                dialog.setColumnSelected("details", false);
            });
            assertFalse(supplyOnFx(applyPreviewBtn::isDisable), "Apply Preview should enable after changes");
            assertEquals(List.of("id", "meta.zone"), supplyOnFx(dialog::getSelectedColumns));
            assertTrue(supplyOnFx(rawCsvArea::getText).contains("tags.0"), "Preview waits for Apply Preview");

            // Click Apply Preview -> async refresh updates both Table columns and Raw CSV
            runOnFx(applyPreviewBtn::fire);
            awaitUntil(() -> supplyOnFx(() ->
                    previewTable.getColumns().size() == 3 && !rawCsvArea.getText().contains("tags.0")), 10_000);

            String subsetCsv = supplyOnFx(rawCsvArea::getText);
            assertTrue(subsetCsv.replace("\"", "").contains("id;meta.zone\n"),
                    "Expected selected subset header, actual:\n" + subsetCsv);

            // Export selected subset to file and verify contents
            Path outCsv = tempDir.resolve("exported.csv");
            CountDownLatch exportDone = new CountDownLatch(1);
            runOnFx(() -> dialog.exportToPath(outCsv, exportDone::countDown));
            assertTrue(exportDone.await(10, TimeUnit.SECONDS));

            List<String> lines = Files.readAllLines(outCsv);
            assertEquals(5, lines.size());
            assertEquals("id;meta.zone", lines.getFirst().replace("\"", ""));
            assertEquals("0;z-0", lines.get(1).replace("\"", ""));

            // Direct export uses staged column deselection even without clicking Apply Preview again
            runOnFx(() -> dialog.setColumnSelected("meta.zone", false));
            Path directOutCsv = tempDir.resolve("exported-direct.csv");
            CountDownLatch directExportDone = new CountDownLatch(1);
            runOnFx(() -> dialog.exportToPath(directOutCsv, directExportDone::countDown));
            assertTrue(directExportDone.await(10, TimeUnit.SECONDS));

            List<String> directLines = Files.readAllLines(directOutCsv);
            assertEquals(5, directLines.size());
            assertEquals("id", directLines.getFirst().replace("\"", ""));
            assertEquals("0", directLines.get(1).replace("\"", ""));

            // Select None disables exportBtn, Select All re-enables it
            Button exportBtn = (Button) scene.lookup("#exportBtn");
            Button selectNoneBtn = (Button) scene.lookup("#selectNoneColsBtn");
            Button selectAllBtn = (Button) scene.lookup("#selectAllColsBtn");
            runOnFx(selectNoneBtn::fire);
            assertTrue(supplyOnFx(exportBtn::isDisable));
            runOnFx(selectAllBtn::fire);
            assertFalse(supplyOnFx(exportBtn::isDisable));
        } finally {
            runOnFx(() -> {
                if (dialog.getScene() != null && dialog.getScene().getWindow() instanceof Stage st) {
                    st.close();
                }
            });
        }
    }

    @Test
    void rowViewWindowKeepsHighlightAfterSwitchingRowWithActiveFilter() throws Exception {
        RowViewWindow window = new RowViewWindow();
        Stage owner = supplyOnFx(() -> {
            Stage st = new Stage();
            st.setScene(new Scene(new StackPane(), 300, 200));
            return st;
        });

        try {
            Map<String, Object> row1 = new LinkedHashMap<>();
            row1.put("id", "first");
            row1.put("targetKey", "alpha");

            Map<String, Object> row2 = new LinkedHashMap<>();
            row2.put("id", "second");
            row2.put("targetKey", "beta");

            runOnFx(() -> {
                window.openJsonWindow(row1, owner.getScene());
                window.getFilterField().setText("first");
                window.openJsonWindow(row2, owner.getScene(), "targetKey");
            });

            // Wait longer than the 120ms filter debounce
            Thread.sleep(250);

            String selectedKey = supplyOnFx(() -> {
                var sel = window.getTreeView().getSelectionModel().getSelectedItem();
                return sel != null && sel.getValue() != null ? sel.getValue().key() : null;
            });
            assertEquals("targetKey", selectedKey, "Debounce must not reset highlightKey selection when switching rows");
        } finally {
            runOnFx(() -> {
                window.closeIfOpen();
                owner.close();
            });
        }
    }

    private static void runOnFx(Runnable action) throws Exception {
        supplyOnFx(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T supplyOnFx(Callable<T> action) throws Exception {
        if (Platform.isFxApplicationThread()) {
            return action.call();
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                result.set(action.call());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for JavaFX thread");
        if (error.get() != null) {
            if (error.get() instanceof Exception ex) throw ex;
            throw new RuntimeException(error.get());
        }
        return result.get();
    }

    private static void awaitUntil(Callable<Boolean> condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Boolean.TRUE.equals(condition.call())) {
                return;
            }
            Thread.sleep(20);
        }
        fail("Condition not met within " + timeoutMs + " ms");
    }
}
