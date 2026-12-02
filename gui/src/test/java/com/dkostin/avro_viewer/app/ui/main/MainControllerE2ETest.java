package com.dkostin.avro_viewer.app.ui.main;

import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.ui.Theme;
import com.dkostin.avro_viewer.app.ui.component.TableViewWindow;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import com.dkostin.avro_viewer.app.ui.config.AppControllerFactory;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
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
