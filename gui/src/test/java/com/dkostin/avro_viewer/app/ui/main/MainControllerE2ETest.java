package com.dkostin.avro_viewer.app.ui.main;

import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.ui.Theme;
import com.dkostin.avro_viewer.app.ui.component.TableViewWindow;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import com.dkostin.avro_viewer.app.ui.config.AppControllerFactory;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.*;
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

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MainControllerE2ETest {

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
    void fullWorkflowStreamingFiltersResetConcurrencyAndPagination(@TempDir Path tempDir) throws Exception {
        Path alphaFile = createDatasetAlpha(tempDir.resolve("dataset_alpha.avro"), 80);
        Path betaFile = createDatasetBeta(tempDir.resolve("dataset_beta.avro"), 30);

        Path rapid1 = createTaggedDataset(tempDir.resolve("rapid_1.avro"), "tag-1", 300);
        Path rapid2 = createTaggedDataset(tempDir.resolve("rapid_2.avro"), "tag-2", 300);
        Path rapid3 = createTaggedDataset(tempDir.resolve("rapid_3.avro"), "tag-3", 300);

        List<String> errors = new CopyOnWriteArrayList<>();

        record Harness(MainController controller, Scene scene, Button applyBtn, Button nextBtn, Button prevBtn, ToggleButton themeToggle) {}

        Harness harness = supplyOnFx(() -> {
            AppContext ctx = new AppContext();
            AppControllerFactory factory = new AppControllerFactory(ctx);
            FXMLLoader loader = new FXMLLoader(MainController.class.getResource("/com/dkostin/avro_viewer/app/ui/main.fxml"));
            loader.setControllerFactory(factory::create);

            Scene scene = new Scene(loader.load(), 1100, 700);
            scene.getStylesheets().setAll(
                    MainController.class.getResource(Theme.BASE.getCssPath()).toExternalForm(),
                    MainController.class.getResource(Theme.DARK.getCssPath()).toExternalForm()
            );
            MainController ctrl = loader.getController();
            ctrl.initTheme(scene);
            ctrl.setErrorHandler((title, ex) -> errors.add(title + ": " + ex.getMessage()));

            Button applyBtn = (Button) scene.lookup("#applyBtn");
            Button nextBtn = (Button) scene.lookup("#nextBtn");
            Button prevBtn = (Button) scene.lookup("#prevBtn");
            ToggleButton themeToggle = (ToggleButton) scene.lookup("#themeToggle");
            return new Harness(ctrl, scene, applyBtn, nextBtn, prevBtn, themeToggle);
        });

        MainController controller = harness.controller();

        // 1. Open dataset_alpha.avro -> progressive stream populates page 0 (50 rows)
        runOnFx(() -> controller.openFilePath(alphaFile));
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning), 10_000);

        assertTrue(errors.isEmpty(), "Unexpected errors: " + errors);
        assertEquals(50, supplyOnFx(() -> controller.getTable().getItems().size()));
        assertEquals("dev-0", supplyOnFx(() -> controller.getTable().getItems().getFirst().get("deviceId")));
        assertEquals(3, supplyOnFx(() -> controller.getTable().getColumns().size())); // #, deviceId, zone

        // 2. Apply multi-group filter search
        runOnFx(() -> {
            controller.getFiltersUi().setSingleFilter("zone", MatchOperation.EQUALS, "west");
            controller.getFiltersUi().addGroup();
            assertEquals(2, controller.getFiltersUi().groupCount());
            harness.applyBtn().fire();
        });
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && supplyOnFx(() -> controller.getTable().getItems().size() == 40), 10_000);

        assertTrue(errors.isEmpty(), "Unexpected errors during search: " + errors);
        assertEquals(40, supplyOnFx(() -> controller.getTable().getItems().size()));

        // 3. Open dataset_beta.avro -> filters MUST be completely reset & clean
        runOnFx(() -> controller.openFilePath(betaFile));
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning), 10_000);

        assertTrue(errors.isEmpty(), "Unexpected errors opening beta: " + errors);
        assertTrue(supplyOnFx(() -> controller.getFiltersUi().getFilterGroups().isEmpty()),
                "Opening a new Avro file must clear all active filter groups");
        assertEquals(0, supplyOnFx(() -> controller.getFiltersUi().countConfiguredRows()));
        assertEquals(1, supplyOnFx(() -> controller.getFiltersUi().groupCount()));
        assertEquals(30, supplyOnFx(() -> controller.getTable().getItems().size()));
        assertEquals(4, supplyOnFx(() -> controller.getTable().getColumns().size())); // #, sensorCode, metric, status
        assertEquals("sns-0", supplyOnFx(() -> controller.getTable().getItems().getFirst().get("sensorCode")));

        // 4. Rapid concurrent file opens -> last file wins cleanly without errors or stale data
        runOnFx(() -> {
            controller.openFilePath(rapid1);
            controller.openFilePath(rapid2);
            controller.openFilePath(rapid3);
        });
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning), 10_000);

        assertTrue(errors.isEmpty(), "Concurrent opens caused errors: " + errors);
        assertEquals(50, supplyOnFx(() -> controller.getTable().getItems().size()));
        assertEquals("tag-3", supplyOnFx(() -> controller.getTable().getItems().getFirst().get("batchTag")));

        // 5. Pagination Next -> Page 2 (seq=50), then Prev -> Page 1 (seq=0)
        runOnFx(() -> harness.nextBtn().fire());
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && Integer.valueOf(50).equals(supplyOnFx(() -> controller.getTable().getItems().getFirst().get("seq"))), 10_000);

        runOnFx(() -> harness.prevBtn().fire());
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && Integer.valueOf(0).equals(supplyOnFx(() -> controller.getTable().getItems().getFirst().get("seq"))), 10_000);

        // 6. Jump directly to page 4 via pageInputField (seq=150), then clamp page 99 -> page 6 (seq=250)
        TextField pageInput = supplyOnFx(() -> (TextField) harness.scene().lookup("#pageInputField"));
        Label pageTotalLabel = supplyOnFx(() -> (Label) harness.scene().lookup("#pageTotalLabel"));
        assertNotNull(pageInput);
        awaitUntil(() -> supplyOnFx(() -> "of 6".equals(pageTotalLabel.getText())), 10_000);

        runOnFx(() -> {
            pageInput.setText("4");
            pageInput.fireEvent(new javafx.event.ActionEvent());
        });
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && Integer.valueOf(150).equals(supplyOnFx(() -> controller.getTable().getItems().getFirst().get("seq"))), 10_000);

        runOnFx(() -> {
            pageInput.setText("99");
            pageInput.fireEvent(new javafx.event.ActionEvent());
        });
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && Integer.valueOf(250).equals(supplyOnFx(() -> controller.getTable().getItems().getFirst().get("seq"))), 10_000);

        // 7. Builder <-> Expr mode toggle round-trip and live expression search
        ToggleButton exprModeBtn = supplyOnFx(() -> (ToggleButton) harness.scene().lookup("#exprModeBtn"));
        ToggleButton builderModeBtn = supplyOnFx(() -> (ToggleButton) harness.scene().lookup("#builderModeBtn"));
        runOnFx(exprModeBtn::fire);
        assertTrue(supplyOnFx(() -> controller.getFiltersUi().isExpressionMode()));

        TextField exprField = supplyOnFx(() -> {
            ScrollPane filtersBody = (ScrollPane) harness.scene().lookup("#filtersBody");
            return (TextField) filtersBody.getContent().lookup("#filterExpressionField");
        });
        assertNotNull(exprField);
        runOnFx(() -> {
            exprField.setText("seq > 294");
            harness.applyBtn().fire();
        });
        awaitUntil(() -> !supplyOnFx(controller::isOperationRunning)
                && supplyOnFx(() -> controller.getTable().getItems().size() == 5), 10_000);

        // Toggle back to Builder preserves parsed criterion
        runOnFx(builderModeBtn::fire);
        assertFalse(supplyOnFx(() -> controller.getFiltersUi().isExpressionMode()));
        assertEquals("seq > 294", supplyOnFx(() -> controller.getFiltersUi().getFilterExpression()));

        // Verify CLI command helper
        String cliCmd = MainController.formatCliQueryCommand(rapid3, "seq > 294", 500);
        assertTrue(cliCmd.startsWith("./avroviewer query "));
        assertTrue(cliCmd.contains("--where 'seq > 294'"));
        assertTrue(cliCmd.contains("--limit 500"));

        assertNull(supplyOnFx(() -> harness.scene().lookup("#fileInfoBtn")),
                "Duplicate Info button should be removed; file badge opens File Info");
        assertNotNull(supplyOnFx(() -> harness.scene().lookup("#fileBadgeBox")));

        // 9. Theme toggle Dark -> Light -> Dark
        assertTrue(supplyOnFx(controller::isDarkTheme));
        runOnFx(() -> harness.themeToggle().fire());
        assertFalse(supplyOnFx(controller::isDarkTheme));
        assertTrue(supplyOnFx(() -> harness.scene().getStylesheets().stream().anyMatch(s -> s.contains("theme-light.css"))));
    }

    @Test
    void formatsMultiLineAndLongCellsForSingleLinePreview() {
        String multiLine = "line1\nline2\r\nline3";
        assertEquals("line1 ↵ line2 ↵ line3", TableViewWindow.formatCellPreview(multiLine));

        String longText = "x".repeat(450);
        String preview = TableViewWindow.formatCellPreview(longText);
        assertEquals(300, preview.length());
        assertTrue(preview.endsWith("…"));

        List<Integer> hugeList = java.util.stream.IntStream.range(0, 10_000).boxed().toList();
        String listPreview = TableViewWindow.formatCellPreview(hugeList);
        assertEquals(300, listPreview.length());
        assertTrue(listPreview.endsWith("…"));
    }

    @Test
    void numericColumnSortsNumericallyRatherThanLexicographically() throws Exception {
        Schema schema = SchemaBuilder.record("NumericSort").fields()
                .requiredInt("seq")
                .endRecord();
        List<Integer> sorted = supplyOnFx(() -> {
            javafx.scene.control.TableView<java.util.Map<String, Object>> tv = new javafx.scene.control.TableView<>();
            TableViewWindow win = new TableViewWindow(tv, new com.dkostin.avro_viewer.app.ui.component.RowViewWindow());
            win.prepareForStream(schema, 0, null);
            win.appendRows(List.of(
                    java.util.Map.of("seq", 100),
                    java.util.Map.of("seq", 2),
                    java.util.Map.of("seq", 10),
                    java.util.Map.of("seq", -5)
            ));
            var seqCol = tv.getColumns().get(1);
            seqCol.setSortType(TableColumn.SortType.ASCENDING);
            tv.getSortOrder().add(seqCol);
            tv.sort();
            return tv.getItems().stream().map(m -> (Integer) m.get("seq")).toList();
        });
        assertEquals(List.of(-5, 2, 10, 100), sorted);
    }

    @Test
    void sortHandlesNaNInfinityAndMixedUnionTypesWithoutContractViolation() throws Exception {
        Schema floatSchema = SchemaBuilder.record("FloatSort").fields()
                .requiredDouble("val")
                .endRecord();

        List<Double> sortedDoubles = supplyOnFx(() -> {
            TableView<java.util.Map<String, Object>> tv = new TableView<>();
            TableViewWindow win = new TableViewWindow(tv, new com.dkostin.avro_viewer.app.ui.component.RowViewWindow());
            win.prepareForStream(floatSchema, 0, null);
            List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
            rows.add(java.util.Map.of("val", Double.NaN));
            rows.add(java.util.Map.of("val", Double.POSITIVE_INFINITY));
            rows.add(java.util.Map.of("val", 1.5));
            rows.add(java.util.Map.of("val", Double.NEGATIVE_INFINITY));
            rows.add(java.util.Map.of("val", -10.0));
            win.appendRows(rows);
            var col = tv.getColumns().get(1);
            col.setSortType(TableColumn.SortType.ASCENDING);
            tv.getSortOrder().add(col);
            tv.sort();
            return tv.getItems().stream().map(m -> (Double) m.get("val")).toList();
        });
        assertEquals(Double.NEGATIVE_INFINITY, sortedDoubles.get(0));
        assertEquals(-10.0, sortedDoubles.get(1));
        assertEquals(1.5, sortedDoubles.get(2));
        assertEquals(Double.POSITIVE_INFINITY, sortedDoubles.get(3));
        assertTrue(Double.isNaN(sortedDoubles.get(4)));

        Schema unionSchema = SchemaBuilder.record("UnionSort").fields()
                .name("u").type().unionOf().nullType().and().booleanType().and().intType().and().doubleType().and().stringType().endUnion().nullDefault()
                .endRecord();

        assertDoesNotThrow(() -> supplyOnFx(() -> {
            TableView<java.util.Map<String, Object>> tv = new TableView<>();
            TableViewWindow win = new TableViewWindow(tv, new com.dkostin.avro_viewer.app.ui.component.RowViewWindow());
            win.prepareForStream(unionSchema, 0, null);
            Object[] values = {null, true, false, 2, 10, 1, "2", "10", Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, "alpha"};
            List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
            for (int i = 0; i < 48; i++) {
                java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("u", values[i % values.length]);
                rows.add(m);
            }
            win.appendRows(rows);
            var col = tv.getColumns().get(1);
            col.setSortType(TableColumn.SortType.ASCENDING);
            tv.getSortOrder().add(col);
            tv.sort();
            return tv.getItems().size();
        }));
    }

    @Test
    void nextMatchesMaxResultsClampAndJsonExportWork(@TempDir Path tempDir) throws Exception {
        Path dataset = createTaggedDataset(tempDir.resolve("paged_search.avro"), "t", 25);
        List<String> errors = new CopyOnWriteArrayList<>();

        record Harness(MainController controller, javafx.stage.Stage stage, Scene scene, Button applyBtn, Button nextMatchesBtn, TextField maxResultsField) {}
        Harness harness = supplyOnFx(() -> {
            AppContext ctx = new AppContext();
            AppControllerFactory factory = new AppControllerFactory(ctx);
            FXMLLoader loader = new FXMLLoader(MainController.class.getResource("/com/dkostin/avro_viewer/app/ui/main.fxml"));
            loader.setControllerFactory(factory::create);
            Scene scene = new Scene(loader.load(), 1100, 700);
            javafx.stage.Stage stage = new javafx.stage.Stage();
            stage.setScene(scene);
            stage.show();
            MainController ctrl = loader.getController();
            ctrl.initTheme(scene);
            ctrl.setErrorHandler((title, ex) -> errors.add(title + ": " + ex.getMessage()));
            return new Harness(
                    ctrl,
                    stage,
                    scene,
                    (Button) scene.lookup("#applyBtn"),
                    (Button) scene.lookup("#nextMatchesBtn"),
                    (TextField) scene.lookup("#maxResultsField")
            );
        });

        try {
            MainController ctrl = harness.controller();
            runOnFx(() -> ctrl.openFilePath(dataset));
            awaitUntil(() -> !supplyOnFx(ctrl::isOperationRunning), 10_000);

            // Max results clamps > 100000 and normalizes "0" -> "1" repeatedly
            runOnFx(() -> harness.maxResultsField().setText("250000"));
            assertEquals("100000", supplyOnFx(() -> harness.maxResultsField().getText()));

            runOnFx(() -> {
                harness.maxResultsField().setText("0");
                harness.maxResultsField().fireEvent(new javafx.event.ActionEvent());
            });
            assertEquals("1", supplyOnFx(() -> harness.maxResultsField().getText()));

            runOnFx(() -> {
                harness.maxResultsField().setText("0");
                harness.maxResultsField().fireEvent(new javafx.event.ActionEvent());
            });
            assertEquals("1", supplyOnFx(() -> harness.maxResultsField().getText()));

            // Resumable search with maxResults=10 and Next 10 ›
            runOnFx(() -> {
                harness.maxResultsField().setText("10");
                ctrl.getFiltersUi().setSingleFilter("seq", MatchOperation.GREATER_THAN, "-1");
                harness.applyBtn().fire();
            });
            awaitUntil(() -> !supplyOnFx(ctrl::isOperationRunning)
                    && supplyOnFx(() -> ctrl.getTable().getItems().size() == 10), 10_000);
            assertTrue(supplyOnFx(() -> harness.nextMatchesBtn().isVisible()));
            assertEquals(0, supplyOnFx(() -> ctrl.getTable().getItems().getFirst().get("seq")));

            runOnFx(() -> harness.nextMatchesBtn().fire());
            awaitUntil(() -> !supplyOnFx(ctrl::isOperationRunning)
                    && Integer.valueOf(10).equals(supplyOnFx(() -> ctrl.getTable().getItems().getFirst().get("seq"))), 10_000);
            assertEquals(10, supplyOnFx(() -> ctrl.getTable().getItems().size()));

            // JSON export (array & jsonl) + cancel safety
            var snapshot = supplyOnFx(() -> {
                var ctxField = ctrl.getClass().getDeclaredField("exportFacade");
                ctxField.setAccessible(true);
                var facade = (com.dkostin.avro_viewer.app.service.api.ExportFacade) ctxField.get(ctrl);
                return facade.captureExportSnapshot(new java.util.ArrayList<>(ctrl.getTable().getItems()));
            });

            Path outJson = tempDir.resolve("export.json");
            CountDownLatch jsonDone = new CountDownLatch(1);
            runOnFx(() -> ctrl.startJsonExport(outJson, snapshot, com.dkostin.avro_viewer.app.domain.model.ExportScope.ALL_MATCHING, false, jsonDone::countDown));
            assertTrue(jsonDone.await(10, TimeUnit.SECONDS));
            var jsonRoot = tools.jackson.databind.json.JsonMapper.builder().build().readTree(java.nio.file.Files.readString(outJson));
            assertTrue(jsonRoot.isArray());
            assertEquals(25, jsonRoot.size());

            Path outJsonl = tempDir.resolve("export.jsonl");
            CountDownLatch jsonlDone = new CountDownLatch(1);
            runOnFx(() -> ctrl.startJsonExport(outJsonl, snapshot, com.dkostin.avro_viewer.app.domain.model.ExportScope.ALL_MATCHING, true, jsonlDone::countDown));
            assertTrue(jsonlDone.await(10, TimeUnit.SECONDS));
            assertEquals(25, java.nio.file.Files.readAllLines(outJsonl).size());

            // Cancellation never triggers errorHandler
            Path outCancel = tempDir.resolve("cancel.json");
            CountDownLatch cancelDone = new CountDownLatch(1);
            runOnFx(() -> {
                ctrl.startJsonExport(outCancel, snapshot, com.dkostin.avro_viewer.app.domain.model.ExportScope.ALL_MATCHING, false, cancelDone::countDown);
                ctrl.cancelActiveJsonExport();
            });
            assertTrue(cancelDone.await(10, TimeUnit.SECONDS));
            assertTrue(errors.isEmpty(), "Unexpected errors: " + errors);
        } finally {
            runOnFx(() -> {
                harness.controller().shutdown();
                harness.stage().close();
            });
        }
    }

    @Test
    void nextScannedOffsetNeverRollsBackWhenStoppedDuringSkip() {
        var stoppedDuringSkip = new com.dkostin.avro_viewer.app.domain.model.SearchResult(
                null, List.of(), com.dkostin.avro_viewer.app.domain.model.StopReason.USER_STOPPED, 2000L, 0.4);
        assertEquals(5000L, MainController.nextScannedOffset(5000L, stoppedDuringSkip));

        var stoppedAfterProgress = new com.dkostin.avro_viewer.app.domain.model.SearchResult(
                null, List.of(), com.dkostin.avro_viewer.app.domain.model.StopReason.USER_STOPPED, 6200L, 0.7);
        assertEquals(6200L, MainController.nextScannedOffset(5000L, stoppedAfterProgress));

        var completedAtEof = new com.dkostin.avro_viewer.app.domain.model.SearchResult(
                null, List.of(), com.dkostin.avro_viewer.app.domain.model.StopReason.COMPLETED, 4800L, 1.0);
        assertEquals(4800L, MainController.nextScannedOffset(5000L, completedAtEof));

        var maxResults = new com.dkostin.avro_viewer.app.domain.model.SearchResult(
                null, List.of(), com.dkostin.avro_viewer.app.domain.model.StopReason.MAX_RESULTS, 5400L, 0.6);
        assertEquals(5400L, MainController.nextScannedOffset(5000L, maxResults));
    }

    @Test
    void snapshotVisibleRowsPreservesSortOrderAndVisibleColumns() throws Exception {
        Schema schema = SchemaBuilder.record("SensorMetric").fields()
                .requiredString("id")
                .requiredString("zone")
                .requiredInt("seq")
                .endRecord();

        List<java.util.Map<String, Object>> snapshot = supplyOnFx(() -> {
            javafx.scene.control.TableView<java.util.Map<String, Object>> tv = new javafx.scene.control.TableView<>();
            TableViewWindow win = new TableViewWindow(tv, new com.dkostin.avro_viewer.app.ui.component.RowViewWindow());
            win.prepareForStream(schema, 0, null);
            win.appendRows(List.of(
                    java.util.Map.of("id", "b", "zone", "east", "seq", 2),
                    java.util.Map.of("id", "a", "zone", "west", "seq", 1)
            ));
            // Sort by "seq" ascending and hide "zone", move "id" after "seq"
            var seqCol = tv.getColumns().stream().filter(c -> "seq".equals(c.getText())).findFirst().orElseThrow();
            var zoneCol = tv.getColumns().stream().filter(c -> "zone".equals(c.getText())).findFirst().orElseThrow();
            var idCol = tv.getColumns().stream().filter(c -> "id".equals(c.getText())).findFirst().orElseThrow();
            zoneCol.setVisible(false);
            tv.getColumns().remove(idCol);
            tv.getColumns().add(idCol);
            tv.getSortOrder().add(seqCol);
            tv.sort();
            return win.snapshotVisibleRows();
        });

        assertEquals(2, snapshot.size());
        assertEquals(List.of("seq", "id"), List.copyOf(snapshot.getFirst().keySet()));
        assertEquals(1, snapshot.getFirst().get("seq"));
        assertEquals(2, snapshot.get(1).get("seq"));
    }

    private static Path createDatasetAlpha(Path path, int count) throws IOException {
        Schema schema = SchemaBuilder.record("DatasetAlpha").fields()
                .requiredString("deviceId")
                .requiredString("zone")
                .endRecord();
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, path.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("deviceId", "dev-" + i);
                rec.put("zone", i % 2 == 0 ? "west" : "east");
                writer.append(rec);
            }
        }
        return path;
    }

    private static Path createDatasetBeta(Path path, int count) throws IOException {
        Schema schema = SchemaBuilder.record("DatasetBeta").fields()
                .requiredString("sensorCode")
                .requiredDouble("metric")
                .requiredString("status")
                .endRecord();
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, path.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("sensorCode", "sns-" + i);
                rec.put("metric", i * 1.5);
                rec.put("status", "OK");
                writer.append(rec);
            }
        }
        return path;
    }

    private static Path createTaggedDataset(Path path, String tag, int count) throws IOException {
        Schema schema = SchemaBuilder.record("TaggedDataset").fields()
                .requiredInt("seq")
                .requiredString("batchTag")
                .endRecord();
        try (DataFileWriter<GenericRecord> writer = new DataFileWriter<>(new GenericDatumWriter<>(schema))) {
            writer.create(schema, path.toFile());
            for (int i = 0; i < count; i++) {
                GenericRecord rec = new GenericData.Record(schema);
                rec.put("seq", i);
                rec.put("batchTag", tag);
                writer.append(rec);
                if ((i + 1) % 50 == 0) {
                    writer.sync();
                }
            }
        }
        return path;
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
