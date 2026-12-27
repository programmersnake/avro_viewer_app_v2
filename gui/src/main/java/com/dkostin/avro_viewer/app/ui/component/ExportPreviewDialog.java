package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.config.FlatteningConfig;
import com.dkostin.avro_viewer.app.domain.model.ExportScope;
import com.dkostin.avro_viewer.app.domain.model.ExportSnapshot;
import com.dkostin.avro_viewer.app.service.api.ExportFacade;
import com.dkostin.avro_viewer.app.service.api.ExportService;
import com.dkostin.avro_viewer.app.service.impl.ExportServiceImpl;
import com.dkostin.avro_viewer.app.ui.config.AppPreferences;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import com.dkostin.avro_viewer.app.util.StructuralFlatteningEngine;
import javafx.application.Platform;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.control.cell.CheckBoxTreeCell;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import org.apache.avro.Schema;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * CSV Export Preview and Configuration Dialog.
 * <p>
 * Sidebar changes stage configuration immediately without freezing the UI;
 * heavy sample loading, flattening, and preview rendering execute off the FX thread
 * on initial open and when the user clicks {@code Apply Preview}.
 */
public class ExportPreviewDialog {

    private static final double AVG_CHAR_WIDTH = 7.8;
    private static final double HEADER_CHAR_WIDTH = 8.4;
    private static final double PADDING_OFFSET = 18.0;
    private static final double HEADER_PADDING_OFFSET = 26.0;
    private static final double MAX_COLUMN_WIDTH = 340.0;
    private static final long PROGRESS_THROTTLE_MS = 100L;
    private static final int MAX_SCHEMA_DISCOVERY_DEPTH = 10;

    private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    private static final ExportService CSV_FORMATTER = new ExportServiceImpl();

    private static final Map<String, Character> DELIMITERS = new LinkedHashMap<>();
    static {
        DELIMITERS.put("Comma (,)", ',');
        DELIMITERS.put("Semicolon (;)", ';');
        DELIMITERS.put("Tab (\\t)", '\t');
        DELIMITERS.put("Pipe (|)", '|');
    }

    private final ExportFacade exportFacade;
    private final AppPreferences preferences;
    private Stage stage;
    private BiConsumer<String, Throwable> errorHandler = ErrorAlert::showError;

    // Sidebar controls
    private RadioButton currentViewRadio;
    private RadioButton allMatchingRadio;
    private Label scopeNoteLabel;
    private RadioButton isolateRadio;
    private RadioButton deepRadio;
    private RadioButton serializeRadio;
    private RadioButton suffixRadio;
    private ComboBox<String> delimiterCombo;
    private ComboBox<Integer> sampleCountCombo;
    private Label columnsCountLabel;
    private Button selectAllColsBtn;
    private Button selectNoneColsBtn;
    private TreeView<ColumnNode> columnSelectionTree;
    private Button applyPreviewBtn;

    // Preview controls
    private Label previewStatsLabel;
    private ToggleGroup previewModeGroup;
    private ToggleButton tableModeBtn;
    private ToggleButton rawModeBtn;
    private BorderPane previewContentPane;
    private TableView<Map<String, String>> previewTable;
    private TextArea rawCsvArea;

    // Bottom bar
    private Label statusLabel;
    private ProgressBar exportProgressBar;
    private VBox exportProgressBox;
    private Button exportBtn;
    private Button cancelBtn;

    private final BooleanProperty globalDisable = new SimpleBooleanProperty(false);
    private final BooleanProperty previewDirty = new SimpleBooleanProperty(false);
    private final BooleanProperty exportDisabled = new SimpleBooleanProperty(false);
    private final AtomicLong previewSeq = new AtomicLong(0);
    private final AtomicLong checklistSeq = new AtomicLong(0);

    private final Set<String> deselectedColumns = new LinkedHashSet<>();
    private final Map<String, CheckBoxTreeItem<ColumnNode>> leafItemsByPath = new LinkedHashMap<>();
    private final Map<String, CheckBoxTreeItem<ColumnNode>> groupItemsByPath = new LinkedHashMap<>();

    private ExportSnapshot currentSnapshot;
    private List<String> rawSampleRecords;
    private FlattenResult lastFlattenResult;
    private List<String> availableColumns = List.of();
    private FlatteningConfig availableColumnsConfig;
    private boolean samplesDirty = true;
    private boolean flattenDirty = true;
    private boolean noSamples = false;
    private String lastClickedPreviewColumn;
    private Task<PreviewResult> activePreviewTask;
    private Task<Void> activeExportTask;
    private boolean updatingControls = false;
    private boolean suppressTreeEvents = false;

    public ExportPreviewDialog(ExportFacade exportFacade) {
        this(exportFacade, AppPreferences.inMemory());
    }

    public ExportPreviewDialog(ExportFacade exportFacade, AppPreferences preferences) {
        this.exportFacade = Objects.requireNonNull(exportFacade, "exportFacade cannot be null");
        this.preferences = Objects.requireNonNull(preferences, "preferences cannot be null");
    }

    public void setErrorHandler(BiConsumer<String, Throwable> errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");
    }

    public Scene getScene() {
        return stage != null ? stage.getScene() : null;
    }

    public boolean isShowing() {
        return stage != null && stage.isShowing();
    }

    public void closeIfOpen() {
        cancelRunningTasks();
        if (stage != null && stage.isShowing()) {
            stage.close();
        }
    }

    /** Returns the currently selected columns in display/export order. */
    public List<String> getSelectedColumns() {
        if (availableColumns.isEmpty()) {
            return List.of();
        }
        List<String> selected = new ArrayList<>();
        for (String col : availableColumns) {
            if (!deselectedColumns.contains(col)) {
                selected.add(col);
            }
        }
        return selected;
    }

    /**
     * Selects or deselects a leaf column path (e.g. {@code "meta.zone"}) or parent group
     * (e.g. {@code "tags"}), cascading nested checkboxes without rebuilding the preview table.
     */
    public void setColumnSelected(String columnOrGroup, boolean selected) {
        if (columnOrGroup == null || columnOrGroup.isEmpty()) return;
        CheckBoxTreeItem<ColumnNode> target = leafItemsByPath.get(columnOrGroup);
        if (target == null) {
            target = groupItemsByPath.get(columnOrGroup);
        }
        if (target != null) {
            suppressTreeEvents = true;
            try {
                target.setSelected(selected);
                syncDeselectedFromTree();
            } finally {
                suppressTreeEvents = false;
            }
            updateColumnCountersOnly();
            markDirty(false, false);
            return;
        }
        boolean changed = selected ? deselectedColumns.remove(columnOrGroup) : deselectedColumns.add(columnOrGroup);
        if (changed) {
            if (!selected && columnOrGroup.equals(lastClickedPreviewColumn)) {
                lastClickedPreviewColumn = null;
            }
            updateColumnCountersOnly();
            markDirty(false, false);
        }
    }

    /**
     * Refreshes the preview (Table + Raw CSV) asynchronously using current sidebar settings.
     */
    public void applyPreview() {
        if (currentSnapshot == null) return;

        long reqId = previewSeq.incrementAndGet();
        checklistSeq.incrementAndGet();
        cancelActivePreview();

        boolean needSamples = samplesDirty || rawSampleRecords == null;
        boolean needFlatten = needSamples || flattenDirty || lastFlattenResult == null;
        FlatteningConfig config = currentFlatteningConfig();
        boolean clearDeselected = needSamples
                || (needFlatten && !Objects.equals(availableColumnsConfig, config));

        ExportSnapshot snapshot = this.currentSnapshot;
        ExportScope scope = currentScope();
        int sampleCount = sampleCountCombo.getValue() != null ? sampleCountCombo.getValue() : 10;
        char delimiter = currentDelimiter();
        List<String> existingSamples = needSamples ? null : rawSampleRecords;
        FlattenResult existingFlattened = needFlatten ? null : lastFlattenResult;
        Set<String> effectiveDeselected = clearDeselected ? Set.of() : Set.copyOf(deselectedColumns);

        setControlsDisabled(true);
        if (needSamples) {
            previewTable.getColumns().clear();
            previewTable.getItems().clear();
            previewTable.setPlaceholder(new Label("Loading sample records…"));
            rawCsvArea.clear();
            previewStatsLabel.setText("");
            statusLabel.setText("Loading sample records…");
        } else {
            statusLabel.setText("Updating preview…");
        }

        Task<PreviewResult> task = new Task<>() {
            @Override
            protected PreviewResult call() throws Exception {
                List<String> samples = needSamples
                        ? exportFacade.getSampleRecords(snapshot, scope, sampleCount)
                        : existingSamples;
                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                    return null;
                }

                if (samples == null || samples.isEmpty()) {
                    List<String> schemaOnly = discoverSchemaColumns(snapshot.schema(), config);
                    return new PreviewResult(List.of(), new FlattenResult(List.of(), new LinkedHashSet<>()),
                            schemaOnly, List.of(), Map.of(), "");
                }

                FlattenResult flattened = needFlatten
                        ? flattenSamples(samples, config, this::isCancelled)
                        : existingFlattened;
                if (isCancelled() || Thread.currentThread().isInterrupted()) {
                    return null;
                }

                List<String> mergedColumns = mergeAvailableColumns(
                        flattened.headers(),
                        discoverSchemaColumns(snapshot.schema(), config),
                        config
                );

                List<String> selectedHeaders = new ArrayList<>();
                for (String h : mergedColumns) {
                    if (!effectiveDeselected.contains(h)) {
                        selectedHeaders.add(h);
                    }
                }

                Map<String, Double> widths = computeColumnWidths(flattened.rows(), selectedHeaders);
                String rawCsv = renderCsvFromFlattened(flattened.rows(), selectedHeaders, delimiter);
                return new PreviewResult(samples, flattened, mergedColumns, selectedHeaders, widths, rawCsv);
            }
        };

        activePreviewTask = task;

        task.setOnSucceeded(_ -> {
            if (activePreviewTask != task || previewSeq.get() != reqId) return;
            PreviewResult result = task.getValue();
            if (result == null) {
                setControlsDisabled(false);
                return;
            }

            rawSampleRecords = result.samples();
            lastFlattenResult = result.flattened();
            availableColumns = result.availableColumns();
            availableColumnsConfig = config;
            if (clearDeselected) {
                deselectedColumns.clear();
            }

            samplesDirty = false;
            flattenDirty = false;
            noSamples = result.samples().isEmpty();
            setPreviewDirty(false);

            rebuildColumnTree();
            applyPreviewResultToViews(result);
            setControlsDisabled(false);
            updateExportButtonState();
        });

        task.setOnCancelled(_ -> {
            if (activePreviewTask != task) return;
            setControlsDisabled(false);
        });

        task.setOnFailed(_ -> {
            if (activePreviewTask != task || previewSeq.get() != reqId) return;
            setControlsDisabled(false);
            errorHandler.accept("Failed to generate preview", task.getException());
            previewTable.setPlaceholder(new Label("Failed to load preview"));
            statusLabel.setText("Preview failed");
        });

        Thread.ofVirtual().name("export-preview-worker").start(task);
    }

    public void show(Scene ownerScene, ExportSnapshot snapshot) {
        Objects.requireNonNull(ownerScene, "ownerScene cannot be null");
        this.currentSnapshot = Objects.requireNonNull(snapshot, "snapshot cannot be null");

        Stage activeStage = stage;
        if (activeStage == null) {
            activeStage = initStage(ownerScene);
            stage = activeStage;
        }
        Scene dialogScene = activeStage.getScene();
        if (dialogScene != null) {
            dialogScene.getStylesheets().setAll(ownerScene.getStylesheets());
        }

        cancelRunningTasks();

        updatingControls = true;
        try {
            deselectedColumns.clear();
            rawSampleRecords = null;
            lastFlattenResult = null;
            availableColumns = List.of();
            availableColumnsConfig = null;
            currentViewRadio.setSelected(true);
            tableModeBtn.setSelected(true);
            previewContentPane.setCenter(previewTable);
        } finally {
            updatingControls = false;
        }

        samplesDirty = true;
        flattenDirty = true;
        noSamples = false;
        setPreviewDirty(false);
        updateScopeLabels();
        applyPreview();

        activeStage.show();
        activeStage.toFront();
    }

    /**
     * Discovers known CSV column dot-paths from an Avro {@link Schema} under {@code config}.
     */
    static List<String> discoverSchemaColumns(Schema schema, FlatteningConfig config) {
        if (schema == null) {
            return List.of();
        }
        Schema rootRecord = unwrapNullable(schema);
        if (rootRecord == null || rootRecord.getType() != Schema.Type.RECORD) {
            return List.of();
        }
        if (config != null && !config.deepFlattening()) {
            List<String> rootFields = new ArrayList<>(rootRecord.getFields().size());
            for (Schema.Field f : rootRecord.getFields()) {
                rootFields.add(f.name());
            }
            return List.copyOf(rootFields);
        }
        List<String> columns = new ArrayList<>();
        Set<String> activeRecords = new HashSet<>();
        collectSchemaLeafPaths(rootRecord, "", 0, config == null || config.indexBasedSuffixing(), activeRecords, columns);
        return List.copyOf(columns);
    }

    private static void collectSchemaLeafPaths(Schema recordSchema,
                                               String prefix,
                                               int depth,
                                               boolean indexBasedArrays,
                                               Set<String> activeRecords,
                                               List<String> out) {
        if (depth > MAX_SCHEMA_DISCOVERY_DEPTH) {
            return;
        }
        String recordName = recordSchema.getFullName();
        if (!activeRecords.add(recordName)) {
            return;
        }
        try {
            for (Schema.Field field : recordSchema.getFields()) {
                String path = prefix.isEmpty() ? field.name() : prefix + "." + field.name();
                Schema effective = unwrapNullable(field.schema());
                if (effective == null) {
                    out.add(path);
                } else if (effective.getType() == Schema.Type.RECORD) {
                    if (depth >= MAX_SCHEMA_DISCOVERY_DEPTH || activeRecords.contains(effective.getFullName())) {
                        out.add(path);
                    } else {
                        collectSchemaLeafPaths(effective, path, depth + 1, indexBasedArrays, activeRecords, out);
                    }
                } else if (effective.getType() == Schema.Type.ARRAY) {
                    // When serialized as JSON, arrays map to a single fixed column at this path;
                    // when indexed (a.0, a.1), actual indices come from flattened sample rows.
                    if (!indexBasedArrays) {
                        out.add(path);
                    }
                } else if (effective.getType() != Schema.Type.MAP) {
                    out.add(path);
                }
            }
        } finally {
            activeRecords.remove(recordName);
        }
    }

    private static Schema unwrapNullable(Schema schema) {
        if (schema == null) return null;
        if (schema.getType() == Schema.Type.UNION) {
            List<Schema> nonNull = new ArrayList<>(schema.getTypes().size());
            for (Schema branch : schema.getTypes()) {
                if (branch.getType() != Schema.Type.NULL) {
                    nonNull.add(branch);
                }
            }
            if (nonNull.size() == 1) {
                return unwrapNullable(nonNull.getFirst());
            }
        }
        return schema;
    }

    private static List<String> mergeAvailableColumns(Collection<String> sampleHeaders,
                                                      List<String> schemaColumns,
                                                      FlatteningConfig config) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        boolean deep = config == null || config.deepFlattening();

        if (deep && !schemaColumns.isEmpty()) {
            // Substitute null-record placeholders (e.g. "meta") with their nested schema leaf paths in order
            for (String h : sampleHeaders) {
                String childPrefix = h + ".";
                List<String> nestedSchemaLeaves = new ArrayList<>();
                for (String sc : schemaColumns) {
                    if (sc.startsWith(childPrefix)) {
                        nestedSchemaLeaves.add(sc);
                    }
                }
                if (!nestedSchemaLeaves.isEmpty()) {
                    merged.addAll(nestedSchemaLeaves);
                } else {
                    merged.add(h);
                }
            }
            merged.addAll(schemaColumns);
        } else {
            merged.addAll(sampleHeaders);
            merged.addAll(schemaColumns);
        }
        return List.copyOf(merged);
    }

    private void cancelRunningTasks() {
        cancelActivePreview();
        if (activeExportTask != null && activeExportTask.isRunning()) {
            activeExportTask.cancel(true);
        }
    }

    private void cancelActivePreview() {
        if (activePreviewTask != null && activePreviewTask.isRunning()) {
            activePreviewTask.cancel(true);
        }
    }

    private void updateScopeLabels() {
        if (currentSnapshot == null) return;
        int rowCount = currentSnapshot.currentRows().size();
        if (currentSnapshot.searchMode()) {
            currentViewRadio.setText("Current view (" + rowCount + " rows)");
            allMatchingRadio.setText("All matching filters");
        } else {
            currentViewRadio.setText("Current " + currentSnapshot.viewDescription() + " (" + rowCount + " rows)");
            allMatchingRadio.setText("All records in file");
        }
        if (currentScope() == ExportScope.CURRENT_VIEW) {
            scopeNoteLabel.setText("Exports current table filters, sort order, and visible columns.");
        } else {
            scopeNoteLabel.setText("Streams full source file in file order; ignores client sort.");
        }
        scopeNoteLabel.setVisible(true);
        scopeNoteLabel.setManaged(true);
    }

    private ExportScope currentScope() {
        return allMatchingRadio != null && allMatchingRadio.isSelected()
                ? ExportScope.ALL_MATCHING
                : ExportScope.CURRENT_VIEW;
    }

    private FlatteningConfig currentFlatteningConfig() {
        return new FlatteningConfig(deepRadio.isSelected(), suffixRadio.isSelected());
    }

    private char currentDelimiter() {
        return DELIMITERS.getOrDefault(delimiterCombo.getValue(), ',');
    }

    private Stage initStage(Scene ownerScene) {
        Stage newStage = new Stage();
        newStage.setTitle("Export to CSV");
        newStage.initOwner(ownerScene.getWindow());
        newStage.initModality(Modality.APPLICATION_MODAL);
        newStage.setMinWidth(860);
        newStage.setMinHeight(580);

        BorderPane root = new BorderPane();
        root.getStyleClass().add("surface");
        root.setLeft(createSidebar());
        root.setCenter(createPreviewArea());
        root.setBottom(createBottomBar());

        bindControlProperties();

        Scene scene = new Scene(root, 1020, 650);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE && (activeExportTask == null || !activeExportTask.isRunning())) {
                handleCancel();
            }
        });
        newStage.setScene(scene);

        newStage.setOnHidden(_ -> cancelRunningTasks());
        return newStage;
    }

    private VBox createSidebar() {
        VBox panel = new VBox(12);
        panel.setPadding(new Insets(14));
        panel.getStyleClass().add("surface-2");

        Label title = new Label("CSV Settings");
        title.getStyleClass().add("h1");

        // Scope
        VBox scopeBox = new VBox(5);
        Label scopeTitle = new Label("SCOPE");
        scopeTitle.getStyleClass().add("section-label");
        ToggleGroup scopeGroup = new ToggleGroup();
        currentViewRadio = new RadioButton("Current view");
        currentViewRadio.setToggleGroup(scopeGroup);
        currentViewRadio.setSelected(true);
        currentViewRadio.setOnAction(_ -> {
            updateScopeLabels();
            markDirty(true, false);
        });

        allMatchingRadio = new RadioButton("All matching records");
        allMatchingRadio.setId("allMatchingRadio");
        allMatchingRadio.setToggleGroup(scopeGroup);
        allMatchingRadio.setOnAction(_ -> {
            updateScopeLabels();
            markDirty(true, false);
        });

        scopeNoteLabel = new Label();
        scopeNoteLabel.getStyleClass().add("caption");
        scopeNoteLabel.setWrapText(true);
        scopeBox.getChildren().addAll(scopeTitle, currentViewRadio, allMatchingRadio, scopeNoteLabel);

        // Object flattening
        VBox modeBox = new VBox(5);
        Label modeTitle = new Label("NESTED OBJECTS");
        modeTitle.getStyleClass().add("section-label");
        ToggleGroup modeGroup = new ToggleGroup();
        boolean prefDeep = preferences.isCsvDeepFlattening();
        deepRadio = new RadioButton("Unpack (a.b.c columns)");
        deepRadio.setId("deepRadio");
        deepRadio.setToggleGroup(modeGroup);
        deepRadio.setSelected(prefDeep);
        deepRadio.setOnAction(_ -> onFlatteningOptionChanged());

        isolateRadio = new RadioButton("Keep as inline JSON");
        isolateRadio.setId("isolateRadio");
        isolateRadio.setToggleGroup(modeGroup);
        isolateRadio.setSelected(!prefDeep);
        isolateRadio.setOnAction(_ -> onFlatteningOptionChanged());
        modeBox.getChildren().addAll(modeTitle, deepRadio, isolateRadio);

        // Array strategy
        VBox arrayBox = new VBox(5);
        Label arrayTitle = new Label("NESTED ARRAYS");
        arrayTitle.getStyleClass().add("section-label");
        ToggleGroup arrayGroup = new ToggleGroup();
        boolean prefSuffix = preferences.isCsvIndexBasedSuffixing();
        suffixRadio = new RadioButton("Unpack by index (a.0, a.1)");
        suffixRadio.setId("suffixRadio");
        suffixRadio.setToggleGroup(arrayGroup);
        suffixRadio.setSelected(prefSuffix);
        suffixRadio.setOnAction(_ -> onFlatteningOptionChanged());

        serializeRadio = new RadioButton("Serialize as JSON");
        serializeRadio.setId("serializeRadio");
        serializeRadio.setToggleGroup(arrayGroup);
        serializeRadio.setSelected(!prefSuffix);
        serializeRadio.setOnAction(_ -> onFlatteningOptionChanged());
        arrayBox.getChildren().addAll(arrayTitle, suffixRadio, serializeRadio);

        // Delimiter + sample count compact row
        VBox formatBox = new VBox(5);
        Label formatTitle = new Label("FORMAT & PREVIEW");
        formatTitle.getStyleClass().add("section-label");

        delimiterCombo = new ComboBox<>();
        delimiterCombo.setId("delimiterCombo");
        delimiterCombo.getItems().addAll(DELIMITERS.keySet());
        String prefDelim = preferences.getCsvDelimiterLabel();
        delimiterCombo.setValue(DELIMITERS.containsKey(prefDelim) ? prefDelim : "Comma (,)");
        delimiterCombo.setMaxWidth(Double.MAX_VALUE);
        delimiterCombo.valueProperty().addListener((_, _, newVal) -> {
            if (updatingControls) return;
            if (newVal != null) {
                preferences.setCsvDelimiterLabel(newVal);
            }
            markDirty(false, false);
        });

        sampleCountCombo = new ComboBox<>();
        sampleCountCombo.setId("sampleCountCombo");
        sampleCountCombo.getItems().addAll(10, 25, 50);
        updatingControls = true;
        sampleCountCombo.setValue(10);
        updatingControls = false;
        sampleCountCombo.setPrefWidth(76);
        sampleCountCombo.valueProperty().addListener((_, _, _) -> {
            if (!updatingControls) {
                markDirty(true, false);
            }
        });

        VBox delimCol = new VBox(3, captionLabel("Delimiter"), delimiterCombo);
        HBox.setHgrow(delimCol, Priority.ALWAYS);
        VBox sampleCol = new VBox(3, captionLabel("Samples"), sampleCountCombo);
        HBox formatRow = new HBox(8, delimCol, sampleCol);
        formatBox.getChildren().addAll(formatTitle, formatRow);

        // Hierarchical include/exclude columns tree
        VBox columnsBox = new VBox(5);
        VBox.setVgrow(columnsBox, Priority.ALWAYS);
        HBox colHeader = new HBox(6);
        colHeader.setAlignment(Pos.CENTER_LEFT);
        Label colTitle = new Label("COLUMNS");
        colTitle.getStyleClass().add("section-label");
        columnsCountLabel = new Label("0 / 0");
        columnsCountLabel.setId("columnsCountLabel");
        columnsCountLabel.getStyleClass().add("caption");
        Region colSpacer = new Region();
        HBox.setHgrow(colSpacer, Priority.ALWAYS);
        selectAllColsBtn = new Button("All");
        selectAllColsBtn.setId("selectAllColsBtn");
        selectAllColsBtn.getStyleClass().add("btn-ghost");
        selectAllColsBtn.setOnAction(_ -> selectAllColumns(true));
        selectNoneColsBtn = new Button("None");
        selectNoneColsBtn.setId("selectNoneColsBtn");
        selectNoneColsBtn.getStyleClass().add("btn-ghost");
        selectNoneColsBtn.setOnAction(_ -> selectAllColumns(false));
        colHeader.getChildren().addAll(colTitle, columnsCountLabel, colSpacer, selectAllColsBtn, selectNoneColsBtn);

        columnSelectionTree = new TreeView<>();
        columnSelectionTree.setId("columnSelectionTree");
        columnSelectionTree.getStyleClass().add("column-tree");
        columnSelectionTree.setShowRoot(false);
        columnSelectionTree.setCellFactory(CheckBoxTreeCell.forTreeView());
        columnSelectionTree.setMinHeight(120);
        columnSelectionTree.setPrefHeight(180);
        VBox.setVgrow(columnSelectionTree, Priority.ALWAYS);
        columnsBox.getChildren().addAll(colHeader, columnSelectionTree);

        panel.getChildren().addAll(
                title,
                new Separator(),
                scopeBox,
                new Separator(),
                modeBox,
                new Separator(),
                arrayBox,
                new Separator(),
                formatBox,
                new Separator(),
                columnsBox
        );

        ScrollPane scrollPane = new ScrollPane(panel);
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.getStyleClass().add("filters-scroll");
        VBox.setVgrow(scrollPane, Priority.ALWAYS);

        // Docked Apply Preview footer always visible at bottom of sidebar
        applyPreviewBtn = new Button("Apply Preview");
        applyPreviewBtn.setId("applyPreviewBtn");
        applyPreviewBtn.getStyleClass().add("btn");
        applyPreviewBtn.setMaxWidth(Double.MAX_VALUE);
        applyPreviewBtn.setOnAction(_ -> applyPreview());

        VBox applyFooter = new VBox(applyPreviewBtn);
        applyFooter.setPadding(new Insets(10, 14, 12, 14));
        applyFooter.getStyleClass().add("surface-2");

        VBox sidebarWrapper = new VBox(scrollPane, new Separator(), applyFooter);
        sidebarWrapper.getStyleClass().add("surface-2");
        sidebarWrapper.setPrefWidth(276);
        sidebarWrapper.setMinWidth(256);
        return sidebarWrapper;
    }

    private static Label captionLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("caption");
        return label;
    }

    private void selectAllColumns(boolean selected) {
        if (leafItemsByPath.isEmpty()) return;
        suppressTreeEvents = true;
        try {
            for (CheckBoxTreeItem<ColumnNode> leaf : leafItemsByPath.values()) {
                leaf.setSelected(selected);
            }
            syncDeselectedFromTree();
        } finally {
            suppressTreeEvents = false;
        }
        updateColumnCountersOnly();
        markDirty(false, false);
    }

    private void onFlatteningOptionChanged() {
        if (updatingControls) return;
        preferences.setCsvDeepFlattening(deepRadio.isSelected());
        preferences.setCsvIndexBasedSuffixing(suffixRadio.isSelected());
        deselectedColumns.clear();
        markDirty(false, true);
        refreshColumnsForCurrentFlattening();
    }

    /**
     * Recomputes the sidebar include/exclude column tree for the newly chosen flattening mode
     * without touching the preview table or Raw CSV (which wait for {@code Apply Preview}).
     */
    private void refreshColumnsForCurrentFlattening() {
        if (currentSnapshot == null || rawSampleRecords == null) return;
        long reqId = checklistSeq.incrementAndGet();
        List<String> samplesSnapshot = rawSampleRecords;
        Schema schema = currentSnapshot.schema();
        FlatteningConfig config = currentFlatteningConfig();

        Thread.ofVirtual().name("export-columns-refresh").start(() -> {
            FlattenResult flattened = flattenSamples(samplesSnapshot, config, () -> checklistSeq.get() != reqId);
            if (checklistSeq.get() != reqId) return;
            List<String> merged = mergeAvailableColumns(
                    flattened.headers(),
                    discoverSchemaColumns(schema, config),
                    config
            );
            Platform.runLater(() -> {
                if (checklistSeq.get() != reqId) return;
                availableColumns = merged;
                availableColumnsConfig = config;
                rebuildColumnTree();
                updateExportButtonState();
            });
        });
    }

    private void markDirty(boolean reloadSamples, boolean reflatten) {
        if (reloadSamples) {
            samplesDirty = true;
        }
        if (reflatten) {
            flattenDirty = true;
        }
        setPreviewDirty(true);
        updateExportButtonState();
        statusLabel.setText("Settings changed — click Apply Preview or Export CSV…");
    }

    private void setPreviewDirty(boolean dirty) {
        previewDirty.set(dirty);
        if (applyPreviewBtn != null) {
            applyPreviewBtn.getStyleClass().removeAll("btn", "btn-primary");
            applyPreviewBtn.getStyleClass().add(dirty ? "btn-primary" : "btn");
        }
    }

    private VBox createPreviewArea() {
        VBox panel = new VBox(10);
        panel.setPadding(new Insets(14));
        panel.getStyleClass().add("surface");

        // Header toolbar
        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label("Preview");
        title.getStyleClass().add("h1");

        previewStatsLabel = new Label();
        previewStatsLabel.setId("previewStatsLabel");
        previewStatsLabel.getStyleClass().add("caption");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox modeBar = new HBox(2);
        modeBar.getStyleClass().add("segmented");
        previewModeGroup = new ToggleGroup();
        tableModeBtn = new ToggleButton("Table");
        tableModeBtn.setId("tableModeBtn");
        tableModeBtn.setToggleGroup(previewModeGroup);
        tableModeBtn.setSelected(true);
        tableModeBtn.setOnAction(_ -> switchPreviewMode(false));

        rawModeBtn = new ToggleButton("Raw CSV");
        rawModeBtn.setId("rawModeBtn");
        rawModeBtn.setToggleGroup(previewModeGroup);
        rawModeBtn.setOnAction(_ -> switchPreviewMode(true));

        previewModeGroup.selectedToggleProperty().addListener((_, oldToggle, newToggle) -> {
            if (newToggle == null && oldToggle != null) {
                oldToggle.setSelected(true);
            }
        });
        modeBar.getChildren().addAll(tableModeBtn, rawModeBtn);

        header.getChildren().addAll(title, previewStatsLabel, spacer, modeBar);

        // Table + Raw CSV views
        previewTable = new TableView<>();
        previewTable.setId("previewTable");
        previewTable.setPlaceholder(new Label("No preview data loaded."));
        configurePreviewTableContextMenu();

        rawCsvArea = new TextArea();
        rawCsvArea.setId("rawCsvArea");
        rawCsvArea.setEditable(false);
        rawCsvArea.setWrapText(false);
        rawCsvArea.getStyleClass().add("code-area");

        previewContentPane = new BorderPane(previewTable);
        VBox.setVgrow(previewContentPane, Priority.ALWAYS);

        panel.getChildren().addAll(header, previewContentPane);
        return panel;
    }

    private void configurePreviewTableContextMenu() {
        previewTable.setRowFactory(_ -> {
            TableRow<Map<String, String>> row = new TableRow<>();
            ContextMenu menu = new ContextMenu();
            MenuItem copyCell = new MenuItem("Copy Cell Value");
            copyCell.setOnAction(_ -> {
                String colName = previewClickedColumn();
                if (!row.isEmpty() && colName != null && !"#".equals(colName)) {
                    copyText(row.getItem().getOrDefault(colName, ""));
                }
            });
            MenuItem copyHeader = new MenuItem("Copy Column Name");
            copyHeader.setOnAction(_ -> {
                String colName = previewClickedColumn();
                if (colName != null && !"#".equals(colName)) {
                    copyText(colName);
                }
            });
            menu.getItems().addAll(copyCell, copyHeader);
            row.contextMenuProperty().bind(
                    javafx.beans.binding.Bindings.when(row.emptyProperty())
                            .then((ContextMenu) null)
                            .otherwise(menu)
            );
            return row;
        });
    }

    private HBox createBottomBar() {
        HBox bar = new HBox(10);
        bar.setPadding(new Insets(8, 14, 8, 14));
        bar.getStyleClass().add("bottombar");
        bar.setAlignment(Pos.CENTER_LEFT);

        statusLabel = new Label("Ready");
        statusLabel.setId("exportStatusLabel");
        statusLabel.getStyleClass().add("caption");
        HBox.setHgrow(statusLabel, Priority.ALWAYS);

        exportProgressBox = new VBox(4);
        exportProgressBox.setAlignment(Pos.CENTER_LEFT);
        exportProgressBox.setPrefWidth(180);
        exportProgressBox.setVisible(false);
        exportProgressBox.setManaged(false);

        exportProgressBar = new ProgressBar(0);
        exportProgressBar.setPrefWidth(180);
        exportProgressBox.getChildren().add(exportProgressBar);

        exportBtn = new Button("Export CSV…");
        exportBtn.setId("exportBtn");
        exportBtn.getStyleClass().add("btn-primary");
        exportBtn.setOnAction(_ -> handleExport());

        cancelBtn = new Button("Close");
        cancelBtn.setId("cancelBtn");
        cancelBtn.getStyleClass().add("btn");
        cancelBtn.setOnAction(_ -> handleCancel());

        bar.getChildren().addAll(statusLabel, exportProgressBox, exportBtn, cancelBtn);
        return bar;
    }

    private void bindControlProperties() {
        currentViewRadio.disableProperty().bind(globalDisable);
        allMatchingRadio.disableProperty().bind(globalDisable);

        BooleanBinding arraysDisableBinding = isolateRadio.selectedProperty().or(globalDisable);
        serializeRadio.disableProperty().bind(arraysDisableBinding);
        suffixRadio.disableProperty().bind(arraysDisableBinding);

        isolateRadio.disableProperty().bind(globalDisable);
        deepRadio.disableProperty().bind(globalDisable);
        delimiterCombo.disableProperty().bind(globalDisable);
        sampleCountCombo.disableProperty().bind(globalDisable);
        selectAllColsBtn.disableProperty().bind(globalDisable);
        selectNoneColsBtn.disableProperty().bind(globalDisable);
        columnSelectionTree.disableProperty().bind(globalDisable);
        applyPreviewBtn.disableProperty().bind(globalDisable.or(previewDirty.not()));
        exportBtn.disableProperty().bind(globalDisable.or(exportDisabled));
    }

    private void switchPreviewMode(boolean rawMode) {
        if (rawMode) {
            rawModeBtn.setSelected(true);
            previewContentPane.setCenter(rawCsvArea);
        } else {
            tableModeBtn.setSelected(true);
            previewContentPane.setCenter(previewTable);
        }
    }

    private void rebuildColumnTree() {
        leafItemsByPath.clear();
        groupItemsByPath.clear();

        CheckBoxTreeItem<ColumnNode> root = new CheckBoxTreeItem<>(new ColumnNode("Columns", null));
        root.setExpanded(true);

        suppressTreeEvents = true;
        try {
            if (!availableColumns.isEmpty()) {
                for (String header : availableColumns) {
                    insertColumnNode(root, header, !deselectedColumns.contains(header));
                }
            }
        } finally {
            suppressTreeEvents = false;
        }

        root.addEventHandler(CheckBoxTreeItem.<ColumnNode>checkBoxSelectionChangedEvent(), event -> {
            if (suppressTreeEvents || !event.wasSelectionChanged()) {
                return;
            }
            syncDeselectedFromTree();
            updateColumnCountersOnly();
            markDirty(false, false);
        });

        columnSelectionTree.setRoot(root);
        updateColumnCountersOnly();
    }

    private void insertColumnNode(CheckBoxTreeItem<ColumnNode> root, String fullPath, boolean selected) {
        String[] parts = fullPath.split("\\.");
        CheckBoxTreeItem<ColumnNode> parent = root;
        StringBuilder prefix = new StringBuilder();

        for (int i = 0; i < parts.length - 1; i++) {
            String segment = parts[i];
            if (!prefix.isEmpty()) {
                prefix.append('.');
            }
            prefix.append(segment);
            String prefixKey = prefix.toString();

            CheckBoxTreeItem<ColumnNode> group = groupItemsByPath.get(prefixKey);
            if (group == null) {
                // If an earlier heterogeneous union inserted a leaf at this exact prefix, convert it into a group + "(value)" child
                CheckBoxTreeItem<ColumnNode> existingLeaf = leafItemsByPath.remove(prefixKey);
                group = new CheckBoxTreeItem<>(new ColumnNode(segment, null));
                group.setExpanded(true);
                groupItemsByPath.put(prefixKey, group);

                if (existingLeaf != null && existingLeaf.getParent() != null) {
                    boolean wasSelected = existingLeaf.isSelected();
                    int idx = existingLeaf.getParent().getChildren().indexOf(existingLeaf);
                    existingLeaf.getParent().getChildren().set(idx, group);
                    CheckBoxTreeItem<ColumnNode> valueLeaf = new CheckBoxTreeItem<>(new ColumnNode("(value)", prefixKey));
                    leafItemsByPath.put(prefixKey, valueLeaf);
                    group.getChildren().add(valueLeaf);
                    valueLeaf.setSelected(wasSelected);
                } else {
                    parent.getChildren().add(group);
                }
            }
            parent = group;
        }

        String leafLabel = parts[parts.length - 1];
        if (groupItemsByPath.containsKey(fullPath)) {
            // Heterogeneous union already promoted this prefix to a group
            CheckBoxTreeItem<ColumnNode> group = groupItemsByPath.get(fullPath);
            CheckBoxTreeItem<ColumnNode> valueLeaf = new CheckBoxTreeItem<>(new ColumnNode("(value)", fullPath));
            leafItemsByPath.put(fullPath, valueLeaf);
            group.getChildren().addFirst(valueLeaf);
            valueLeaf.setSelected(selected);
            return;
        }

        CheckBoxTreeItem<ColumnNode> leaf = new CheckBoxTreeItem<>(new ColumnNode(leafLabel, fullPath));
        leafItemsByPath.put(fullPath, leaf);
        parent.getChildren().add(leaf);
        // Set selection after attaching to parent so CheckBoxTreeItem propagates state upward cleanly
        leaf.setSelected(selected);
    }

    private void syncDeselectedFromTree() {
        for (Map.Entry<String, CheckBoxTreeItem<ColumnNode>> entry : leafItemsByPath.entrySet()) {
            if (entry.getValue().isSelected()) {
                deselectedColumns.remove(entry.getKey());
            } else {
                deselectedColumns.add(entry.getKey());
            }
        }
        if (lastClickedPreviewColumn != null && deselectedColumns.contains(lastClickedPreviewColumn)) {
            lastClickedPreviewColumn = null;
        }
    }

    private void updateColumnCountersOnly() {
        int totalCols = availableColumns.size();
        if (totalCols == 0) {
            columnsCountLabel.setText("0 / 0");
            return;
        }
        int selectedCols = 0;
        for (String col : availableColumns) {
            if (!deselectedColumns.contains(col)) {
                selectedCols++;
            }
        }
        columnsCountLabel.setText(selectedCols + " / " + totalCols);
        updateExportButtonState();
    }

    private void updateExportButtonState() {
        boolean columnsMatchCurrentConfig = Objects.equals(availableColumnsConfig, currentFlatteningConfig());
        if (samplesDirty || !columnsMatchCurrentConfig) {
            exportDisabled.set(false);
            return;
        }
        if (noSamples) {
            exportDisabled.set(true);
            return;
        }
        if (!availableColumns.isEmpty() && deselectedColumns.size() >= availableColumns.size()) {
            exportDisabled.set(true);
            return;
        }
        exportDisabled.set(false);
    }

    private void applyPreviewResultToViews(PreviewResult result) {
        if (result.samples().isEmpty()) {
            previewTable.getColumns().clear();
            previewTable.getItems().clear();
            previewTable.setPlaceholder(new Label("No records to preview"));
            rawCsvArea.clear();
            previewStatsLabel.setText("0 rows");
            statusLabel.setText("No records found in current context");
            return;
        }

        int totalCols = result.availableColumns().size();
        int selectedCount = result.selectedHeaders().size();
        int rowCount = result.flattened().rows().size();

        if (selectedCount == 0) {
            lastClickedPreviewColumn = null;
            previewTable.getColumns().clear();
            previewTable.getItems().clear();
            previewTable.setPlaceholder(new Label("No columns selected"));
            rawCsvArea.clear();
            previewStatsLabel.setText("· 0 / " + totalCols + " columns · " + rowCount + " rows");
            statusLabel.setText("Select at least one column");
            return;
        }

        previewTable.setPlaceholder(new Label("No preview data loaded."));
        updatePreviewTableAtomic(result.flattened().rows(), result.selectedHeaders(), result.columnWidths());
        rawCsvArea.setText(result.rawCsv());

        if (selectedCount == totalCols) {
            previewStatsLabel.setText("· " + totalCols + " columns · " + rowCount + " rows");
        } else {
            previewStatsLabel.setText("· " + selectedCount + " / " + totalCols + " selected · " + rowCount + " rows");
        }
        statusLabel.setText("Preview ready");
    }

    private void updatePreviewTableAtomic(List<Map<String, String>> rows,
                                          List<String> headers,
                                          Map<String, Double> precomputedWidths) {
        lastClickedPreviewColumn = null;
        List<TableColumn<Map<String, String>, String>> cols = new ArrayList<>(headers.size() + 1);

        TableColumn<Map<String, String>, String> idxCol = new TableColumn<>("#");
        idxCol.setPrefWidth(46);
        idxCol.setMinWidth(42);
        idxCol.setMaxWidth(64);
        idxCol.setSortable(false);
        idxCol.setCellFactory(_ -> new TableCell<>() {
            {
                getStyleClass().add("row-index-cell");
                setOnMousePressed(_ -> lastClickedPreviewColumn = null);
                setOnContextMenuRequested(_ -> lastClickedPreviewColumn = null);
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText((empty || getTableRow() == null || getTableRow().getItem() == null)
                        ? null
                        : String.valueOf(getIndex() + 1));
            }
        });
        cols.add(idxCol);

        for (String header : headers) {
            TableColumn<Map<String, String>, String> col = new TableColumn<>(header);
            col.setPrefWidth(precomputedWidths.getOrDefault(header, 120.0));
            col.setCellValueFactory(data -> new ReadOnlyStringWrapper(
                    TableViewWindow.formatCellPreview(data.getValue().get(header))
            ));
            col.setCellFactory(_ -> new TableCell<>() {
                {
                    setOnMousePressed(_ -> lastClickedPreviewColumn = header);
                    setOnContextMenuRequested(_ -> lastClickedPreviewColumn = header);
                }

                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : item);
                }
            });
            cols.add(col);
        }

        previewTable.getColumns().setAll(cols);
        previewTable.getItems().setAll(rows);
    }

    private String previewClickedColumn() {
        if (lastClickedPreviewColumn != null && !"#".equals(lastClickedPreviewColumn)) {
            return lastClickedPreviewColumn;
        }
        TablePosition<?, ?> pos = previewTable.getFocusModel().getFocusedCell();
        if (pos != null && pos.getTableColumn() != null) {
            return pos.getTableColumn().getText();
        }
        return null;
    }

    private static FlattenResult flattenSamples(List<String> samples,
                                                FlatteningConfig config,
                                                java.util.function.BooleanSupplier isCancelled) {
        List<Map<String, String>> rows = new ArrayList<>(samples.size());
        LinkedHashSet<String> headers = new LinkedHashSet<>();

        for (String json : samples) {
            if (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                break;
            }
            JsonNode node = JSON_MAPPER.readTree(json);
            Map<String, String> flatRow = StructuralFlatteningEngine.flatten(node, config);
            rows.add(flatRow);
            headers.addAll(flatRow.keySet());
        }
        return new FlattenResult(rows, headers);
    }

    private static Map<String, Double> computeColumnWidths(List<Map<String, String>> rows, List<String> headers) {
        Map<String, Double> widths = new LinkedHashMap<>(headers.size());
        for (String header : headers) {
            double maxW = header.length() * HEADER_CHAR_WIDTH + HEADER_PADDING_OFFSET;
            for (Map<String, String> row : rows) {
                String rawVal = row.get(header);
                if (rawVal != null && !rawVal.isEmpty()) {
                    double w = TableViewWindow.formatCellPreview(rawVal).length() * AVG_CHAR_WIDTH + PADDING_OFFSET;
                    if (w > maxW) {
                        maxW = w;
                    }
                }
            }
            widths.put(header, Math.min(maxW, MAX_COLUMN_WIDTH));
        }
        return widths;
    }

    private static String renderCsvFromFlattened(List<Map<String, String>> rows,
                                                 List<String> selectedHeaders,
                                                 char delimiter) throws IOException {
        return CSV_FORMATTER.formatCsv(rows, selectedHeaders, delimiter);
    }

    private static void copyText(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text != null ? text : "");
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void handleExport() {
        if (currentSnapshot == null) return;
        ExportScope scope = currentScope();

        FileChooser fc = new FileChooser();
        fc.setTitle("Save CSV Export");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV files (*.csv)", "*.csv"));
        fc.setInitialFileName("export-" + currentSnapshot.fileNameSuffix(scope) + ".csv");
        preferences.getLastDirectory().ifPresent(dir -> fc.setInitialDirectory(dir.toFile()));

        File outFile = fc.showSaveDialog(stage);
        if (outFile == null) return;
        preferences.setLastDirectory(outFile.toPath().getParent());

        exportToPath(outFile.toPath(), null);
    }

    /**
     * Executes streaming CSV export to {@code outPath} off the FX thread using live sidebar settings.
     */
    public void exportToPath(Path outPath, Runnable onComplete) {
        if (currentSnapshot == null) return;

        ExportScope scope = currentScope();
        char delim = currentDelimiter();
        FlatteningConfig config = currentFlatteningConfig();
        boolean columnsMatchCurrentConfig = Objects.equals(availableColumnsConfig, config);
        List<String> selectedColumns = (!columnsMatchCurrentConfig || deselectedColumns.isEmpty())
                ? null
                : getSelectedColumns();
        if (selectedColumns != null && selectedColumns.isEmpty()) {
            statusLabel.setText("Select at least one column to export");
            return;
        }

        exportProgressBox.setVisible(true);
        exportProgressBox.setManaged(true);
        setControlsDisabled(true);
        cancelBtn.setText("Cancel Export");
        exportProgressBar.setProgress(0);
        statusLabel.setText("Initializing export…");

        AtomicLong lastProgressUpdate = new AtomicLong(0L);
        AtomicLong recordsWritten = new AtomicLong(0L);

        Task<Void> exportTask = new Task<>() {
            @Override
            protected Void call() throws Exception {
                long count = exportFacade.exportToCsvStreaming(
                        outPath,
                        currentSnapshot,
                        scope,
                        config,
                        delim,
                        selectedColumns,
                        (pass, current, total) -> {
                            if (isCancelled()) return;
                            long now = System.currentTimeMillis();
                            if (pass == 1) {
                                if (now - lastProgressUpdate.get() >= PROGRESS_THROTTLE_MS || current == 1) {
                                    lastProgressUpdate.set(now);
                                    Platform.runLater(() -> {
                                        statusLabel.setText("Analyzing schema (" + PresentationFormatter.formatCount(current) + " records)…");
                                        exportProgressBar.setProgress(ProgressIndicator.INDETERMINATE_PROGRESS);
                                    });
                                }
                            } else if (pass == 2) {
                                if (now - lastProgressUpdate.get() >= PROGRESS_THROTTLE_MS || current == total) {
                                    lastProgressUpdate.set(now);
                                    double progress = total > 0 ? (double) current / total : ProgressIndicator.INDETERMINATE_PROGRESS;
                                    String msg = total > 0
                                            ? "Writing " + PresentationFormatter.formatCount(current) + " / " + PresentationFormatter.formatCount(total) + "…"
                                            : "Writing " + PresentationFormatter.formatCount(current) + " records…";
                                    Platform.runLater(() -> {
                                        statusLabel.setText(msg);
                                        exportProgressBar.setProgress(progress);
                                    });
                                }
                            }
                        }
                );
                recordsWritten.set(count);
                return null;
            }
        };

        activeExportTask = exportTask;

        exportTask.setOnSucceeded(_ -> {
            finishExportUi();
            String msg = "✓ Exported " + PresentationFormatter.formatCount(recordsWritten.get())
                    + " records (" + currentSnapshot.scopeDescription(scope) + ") to " + outPath.getFileName();
            statusLabel.setText(msg);
            if (onComplete != null) {
                onComplete.run();
            }
        });

        exportTask.setOnFailed(_ -> {
            finishExportUi();
            errorHandler.accept("Export failed", exportTask.getException());
            statusLabel.setText("Export failed");
        });

        exportTask.setOnCancelled(_ -> {
            finishExportUi();
            statusLabel.setText("Export cancelled");
        });

        Thread.ofVirtual().name("csv-exporter").start(exportTask);
    }

    private void finishExportUi() {
        exportProgressBox.setVisible(false);
        exportProgressBox.setManaged(false);
        setControlsDisabled(false);
        cancelBtn.setText("Close");
        updateExportButtonState();
    }

    private void handleCancel() {
        if (activeExportTask != null && activeExportTask.isRunning()) {
            activeExportTask.cancel(true);
        } else {
            cancelRunningTasks();
            stage.close();
        }
    }

    private void setControlsDisabled(boolean disabled) {
        globalDisable.set(disabled);
    }

    /** Node rendered inside the hierarchical column include/exclude tree. */
    public record ColumnNode(String label, String columnPath) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record FlattenResult(List<Map<String, String>> rows, LinkedHashSet<String> headers) {}

    private record PreviewResult(
            List<String> samples,
            FlattenResult flattened,
            List<String> availableColumns,
            List<String> selectedHeaders,
            Map<String, Double> columnWidths,
            String rawCsv
    ) {}
}
