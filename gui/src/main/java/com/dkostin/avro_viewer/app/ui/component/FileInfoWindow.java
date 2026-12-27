package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.FieldRule;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.service.impl.AtomicFileWriter;
import com.dkostin.avro_viewer.app.ui.config.AppPreferences;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.apache.avro.Schema;
import org.apache.avro.SchemaFormatter;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Non-modal window displaying Avro file overview, schema fields & constraints,
 * searchable AVSC JSON, and header metadata.
 */
public class FileInfoWindow {

    private static final Set<String> DETAIL_GRID_RULE_LABELS = Set.of("Required", "Default value", "Documentation");

    private Stage stage;
    private AvroFileInfo currentInfo;
    private SchemaNode cachedRootNode;
    private int totalFieldCount = 0;
    private Consumer<String> onFilterByPath;
    private final AtomicLong countRequestSeq = new AtomicLong(0);
    private final AppPreferences preferences;
    private BiConsumer<String, Throwable> errorHandler = ErrorAlert::showError;

    public FileInfoWindow() {
        this(AppPreferences.inMemory());
    }

    public FileInfoWindow(AppPreferences preferences) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
    }

    // Overview controls
    private Label fileNameLabel;
    private Label filePathLabel;
    private Label sizeLabel;
    private Label rowsLabel;
    private ProgressIndicator rowsSpinner;
    private Label codecLabel;
    private Label modifiedLabel;
    private Label schemaNameLabel;
    private Label schemaStatsLabel;

    // Segmented toggle
    private ToggleGroup sectionToggleGroup;
    private ToggleButton fieldsBtn;
    private ToggleButton schemaBtn;
    private ToggleButton metadataBtn;
    private String lastSelectedSection = "fields";

    // View containers
    private BorderPane contentPane;
    private Node fieldsView;
    private Node schemaView;
    private Node metadataView;

    // Fields view controls
    private TextField fieldsFilterField;
    private Label fieldsMatchCountLabel;
    private TreeTableView<SchemaNode> fieldsTreeTable;
    private VBox rulesDetailPanel;
    private Label rulePathLabel;
    private Label ruleTypeLabel;
    private Label ruleRequiredLabel;
    private Label ruleDefaultLabel;
    private Label ruleDocLabel;
    private VBox rulesListContainer;
    private Button filterByThisBtn;
    private Button copyFieldPathBtn;

    // Schema view controls
    private TextArea schemaTextArea;
    private TextField schemaSearchField;
    private Label schemaMatchLabel;
    private ToggleButton compactJsonToggle;
    private Button copySchemaBtn;
    private Button saveSchemaBtn;
    private final List<Integer> schemaMatchOffsets = new ArrayList<>();
    private int currentSchemaMatchIdx = -1;

    // Metadata view controls
    private TableView<Map.Entry<String, String>> metadataTable;
    private CheckBox showSystemKeysCheckBox;

    public void setErrorHandler(BiConsumer<String, Throwable> errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");
    }

    public void show(Scene ownerScene,
                     AvroFileInfo info,
                     Supplier<OptionalLong> knownCountSupplier,
                     Callable<Long> countSupplier,
                     Consumer<String> onFilterByPath) {
        Objects.requireNonNull(ownerScene, "ownerScene");
        this.currentInfo = Objects.requireNonNull(info, "info");
        this.onFilterByPath = onFilterByPath;

        Stage activeStage = stage;
        if (activeStage == null) {
            activeStage = initStage(ownerScene);
            stage = activeStage;
        }
        syncStyles(ownerScene.getStylesheets());

        refresh(info, knownCountSupplier, countSupplier);

        activeStage.show();
        activeStage.toFront();
    }

    public void refresh(AvroFileInfo info,
                        Supplier<OptionalLong> knownCountSupplier,
                        Callable<Long> countSupplier) {
        this.currentInfo = Objects.requireNonNull(info, "info");
        if (stage == null) return;

        stage.setTitle(info.fileName() + " — File Info");
        updateOverview(info);
        updateFieldsView(info);
        updateSchemaView(info);
        updateMetadataView(info);
        triggerRowCount(knownCountSupplier, countSupplier);
    }

    public boolean isShowing() {
        return stage != null && stage.isShowing();
    }

    public void closeIfOpen() {
        countRequestSeq.incrementAndGet();
        if (stage != null && stage.isShowing()) {
            stage.close();
        }
    }

    public Scene getScene() {
        return stage != null ? stage.getScene() : null;
    }

    public void syncStyles(ObservableList<String> stylesheets) {
        if (stage != null && stage.getScene() != null && stylesheets != null) {
            stage.getScene().getStylesheets().setAll(stylesheets);
        }
    }

    // ---------------- UI Initialization ----------------

    private Stage initStage(Scene ownerScene) {
        Stage newStage = new Stage();
        newStage.setTitle("File Info");
        newStage.initOwner(ownerScene.getWindow());
        newStage.initModality(Modality.NONE);
        newStage.setMinWidth(760);
        newStage.setMinHeight(540);

        BorderPane rootLayout = new BorderPane();
        rootLayout.getStyleClass().add("surface");

        VBox topContainer = new VBox(8);
        topContainer.setPadding(new Insets(10, 12, 8, 12));
        topContainer.getChildren().addAll(createOverviewCard(), createSegmentedBar());
        rootLayout.setTop(topContainer);

        contentPane = new BorderPane();
        contentPane.setPadding(new Insets(0, 12, 12, 12));
        rootLayout.setCenter(contentPane);

        createFieldsView();
        createSchemaView();
        createMetadataView();

        selectSection(lastSelectedSection);

        Scene scene = new Scene(rootLayout, 880, 660);
        if (ownerScene.getStylesheets() != null) {
            scene.getStylesheets().setAll(ownerScene.getStylesheets());
        }

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                newStage.close();
            }
        });

        newStage.setOnCloseRequest(_ -> countRequestSeq.incrementAndGet());
        newStage.setScene(scene);
        return newStage;
    }

    private Node createOverviewCard() {
        VBox card = new VBox(6);
        card.getStyleClass().add("card");
        card.setPadding(new Insets(10, 12, 10, 12));

        // Row 1: File name + compact metric pills + Copy path
        HBox topRow = new HBox(8);
        topRow.setAlignment(Pos.CENTER_LEFT);

        fileNameLabel = new Label();
        fileNameLabel.getStyleClass().add("h1");

        sizeLabel = new Label();
        sizeLabel.getStyleClass().add("info-pill");

        HBox rowsBox = new HBox(4);
        rowsBox.setAlignment(Pos.CENTER_LEFT);
        rowsBox.getStyleClass().add("info-pill");
        rowsLabel = new Label();
        rowsSpinner = new ProgressIndicator();
        rowsSpinner.setPrefSize(12, 12);
        rowsSpinner.setVisible(false);
        rowsSpinner.setManaged(false);
        rowsBox.getChildren().addAll(rowsLabel, rowsSpinner);

        codecLabel = new Label();
        codecLabel.getStyleClass().add("info-pill");

        modifiedLabel = new Label();
        modifiedLabel.getStyleClass().add("info-pill");

        Button copyPathBtn = new Button("Copy path");
        copyPathBtn.getStyleClass().add("btn");
        copyPathBtn.setOnAction(_ -> {
            if (currentInfo != null) {
                copyToClipboard(currentInfo.path().toString(), copyPathBtn, "Copied!");
            }
        });

        Region spacer1 = new Region();
        HBox.setHgrow(spacer1, Priority.ALWAYS);
        topRow.getChildren().addAll(fileNameLabel, sizeLabel, rowsBox, codecLabel, modifiedLabel, spacer1, copyPathBtn);

        // Row 2: Full path + Schema summary
        HBox subRow = new HBox(12);
        subRow.setAlignment(Pos.CENTER_LEFT);

        filePathLabel = new Label();
        filePathLabel.getStyleClass().add("caption");
        filePathLabel.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        HBox.setHgrow(filePathLabel, Priority.ALWAYS);

        schemaNameLabel = new Label();
        schemaNameLabel.getStyleClass().addAll("caption", "strong");

        schemaStatsLabel = new Label();
        schemaStatsLabel.getStyleClass().add("caption");

        subRow.getChildren().addAll(filePathLabel, schemaNameLabel, schemaStatsLabel);

        card.getChildren().addAll(topRow, subRow);
        return card;
    }

    private Node createSegmentedBar() {
        HBox bar = new HBox(4);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("segmented");

        sectionToggleGroup = new ToggleGroup();

        fieldsBtn = new ToggleButton("Fields");
        fieldsBtn.setId("fieldsBtn");
        fieldsBtn.setToggleGroup(sectionToggleGroup);
        fieldsBtn.setOnAction(_ -> selectSection("fields"));

        schemaBtn = new ToggleButton("Schema");
        schemaBtn.setId("schemaBtn");
        schemaBtn.setToggleGroup(sectionToggleGroup);
        schemaBtn.setOnAction(_ -> selectSection("schema"));

        metadataBtn = new ToggleButton("Metadata");
        metadataBtn.setId("metadataBtn");
        metadataBtn.setToggleGroup(sectionToggleGroup);
        metadataBtn.setOnAction(_ -> selectSection("metadata"));

        // Prevent deselecting the active tab
        sectionToggleGroup.selectedToggleProperty().addListener((_, _, newToggle) -> {
            if (newToggle == null) {
                selectSection(lastSelectedSection);
            }
        });

        bar.getChildren().addAll(fieldsBtn, schemaBtn, metadataBtn);
        return bar;
    }

    private void selectSection(String section) {
        this.lastSelectedSection = section;
        switch (section) {
            case "schema" -> {
                schemaBtn.setSelected(true);
                contentPane.setCenter(schemaView);
            }
            case "metadata" -> {
                metadataBtn.setSelected(true);
                contentPane.setCenter(metadataView);
            }
            default -> {
                fieldsBtn.setSelected(true);
                contentPane.setCenter(fieldsView);
            }
        }
    }

    // ---------------- Section 1: Fields Tree & Rules ----------------

    private void createFieldsView() {
        VBox leftBox = new VBox(8);

        HBox filterToolbar = new HBox(8);
        filterToolbar.setAlignment(Pos.CENTER_LEFT);

        fieldsFilterField = new TextField();
        fieldsFilterField.setId("fieldsFilterField");
        fieldsFilterField.setPromptText("Filter fields…");
        HBox.setHgrow(fieldsFilterField, Priority.ALWAYS);
        fieldsFilterField.textProperty().addListener((_, _, newVal) -> filterFields(newVal));

        fieldsMatchCountLabel = new Label();
        fieldsMatchCountLabel.setId("fieldsMatchCountLabel");
        fieldsMatchCountLabel.getStyleClass().add("caption");

        Button expandAllBtn = new Button("Expand all");
        expandAllBtn.getStyleClass().add("btn-ghost");
        expandAllBtn.setOnAction(_ -> setTreeExpanded(fieldsTreeTable.getRoot(), true));

        Button collapseAllBtn = new Button("Collapse all");
        collapseAllBtn.getStyleClass().add("btn-ghost");
        collapseAllBtn.setOnAction(_ -> {
            setTreeExpanded(fieldsTreeTable.getRoot(), false);
            if (fieldsTreeTable.getRoot() != null) {
                fieldsTreeTable.getRoot().setExpanded(true);
            }
        });

        filterToolbar.getChildren().addAll(fieldsFilterField, fieldsMatchCountLabel, expandAllBtn, collapseAllBtn);

        fieldsTreeTable = new TreeTableView<>();
        fieldsTreeTable.setShowRoot(false);
        fieldsTreeTable.getStyleClass().add("tree-table-view");
        fieldsTreeTable.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(fieldsTreeTable, Priority.ALWAYS);

        TreeTableColumn<SchemaNode, String> nameCol = new TreeTableColumn<>("Name");
        nameCol.setPrefWidth(210);
        nameCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(param.getValue().getValue().name()));

        TreeTableColumn<SchemaNode, String> typeCol = new TreeTableColumn<>("Type");
        typeCol.setPrefWidth(160);
        typeCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(param.getValue().getValue().typeDisplay()));

        TreeTableColumn<SchemaNode, String> reqCol = new TreeTableColumn<>("Required");
        reqCol.setPrefWidth(75);
        reqCol.setMaxWidth(95);
        reqCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(param.getValue().getValue().nullable() ? "No" : "Yes"));

        TreeTableColumn<SchemaNode, String> defCol = new TreeTableColumn<>("Default");
        defCol.setPrefWidth(95);
        defCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(
                param.getValue().getValue().defaultValue() != null ? param.getValue().getValue().defaultValue() : "—"));

        fieldsTreeTable.getColumns().addAll(List.of(nameCol, typeCol, reqCol, defCol));

        fieldsTreeTable.getSelectionModel().selectedItemProperty().addListener((_, _, newSelection) -> {
            if (newSelection != null && newSelection.getValue() != null) {
                displayNodeDetails(newSelection.getValue());
            } else {
                clearNodeDetails();
            }
        });

        // Double-click or context menu for quick path copy & filter generation
        fieldsTreeTable.setRowFactory(_ -> {
            TreeTableRow<SchemaNode> row = new TreeTableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty() && row.getItem() != null) {
                    String path = row.getItem().path();
                    if (!path.isEmpty() && onFilterByPath != null) {
                        onFilterByPath.accept(path);
                    }
                }
            });

            ContextMenu menu = new ContextMenu();
            MenuItem copyPathItem = new MenuItem("Copy Field Path");
            copyPathItem.setOnAction(_ -> {
                if (row.getItem() != null && !row.getItem().path().isEmpty()) {
                    copyToClipboard(row.getItem().path(), null, null);
                }
            });
            MenuItem copyTypeItem = new MenuItem("Copy Type");
            copyTypeItem.setOnAction(_ -> {
                if (row.getItem() != null) {
                    copyToClipboard(row.getItem().typeDisplay(), null, null);
                }
            });
            MenuItem filterItem = new MenuItem("Filter by this field");
            filterItem.setOnAction(_ -> {
                if (row.getItem() != null && !row.getItem().path().isEmpty() && onFilterByPath != null) {
                    onFilterByPath.accept(row.getItem().path());
                }
            });
            menu.getItems().addAll(copyPathItem, copyTypeItem, new SeparatorMenuItem(), filterItem);
            menu.setOnShowing(_ -> {
                boolean hasPath = row.getItem() != null && !row.getItem().path().isEmpty();
                copyPathItem.setDisable(!hasPath);
                filterItem.setDisable(!hasPath || onFilterByPath == null);
            });
            row.contextMenuProperty().bind(
                    javafx.beans.binding.Bindings.when(row.emptyProperty())
                            .then((ContextMenu) null)
                            .otherwise(menu)
            );
            return row;
        });

        KeyCodeCombination copyShortcut = new KeyCodeCombination(KeyCode.C, KeyCombination.SHORTCUT_DOWN);
        fieldsTreeTable.setOnKeyPressed(e -> {
            if (copyShortcut.match(e)) {
                TreeItem<SchemaNode> sel = fieldsTreeTable.getSelectionModel().getSelectedItem();
                if (sel != null && sel.getValue() != null && !sel.getValue().path().isEmpty()) {
                    copyToClipboard(sel.getValue().path(), copyFieldPathBtn, "Copied!");
                    e.consume();
                }
            }
        });

        leftBox.getChildren().addAll(filterToolbar, fieldsTreeTable);

        // Right: Rules & Details Panel with scrollable constraints list
        rulesDetailPanel = new VBox(10);
        rulesDetailPanel.setPrefWidth(290);
        rulesDetailPanel.setMinWidth(240);
        rulesDetailPanel.getStyleClass().add("card");
        rulesDetailPanel.setPadding(new Insets(12));

        Label detailsTitle = new Label("Field Details");
        detailsTitle.getStyleClass().add("h2");

        rulePathLabel = new Label("Select a field");
        rulePathLabel.getStyleClass().add("strong");
        rulePathLabel.setWrapText(true);

        GridPane detailsGrid = new GridPane();
        detailsGrid.setHgap(8);
        detailsGrid.setVgap(4);

        ruleTypeLabel = new Label("—");
        ruleTypeLabel.setWrapText(true);
        ruleRequiredLabel = new Label("—");
        ruleDefaultLabel = new Label("—");
        ruleDocLabel = new Label("—");
        ruleDocLabel.setWrapText(true);

        detailsGrid.add(createMutedLabel("Type:"), 0, 0);
        detailsGrid.add(ruleTypeLabel, 1, 0);
        detailsGrid.add(createMutedLabel("Required:"), 0, 1);
        detailsGrid.add(ruleRequiredLabel, 1, 1);
        detailsGrid.add(createMutedLabel("Default:"), 0, 2);
        detailsGrid.add(ruleDefaultLabel, 1, 2);
        detailsGrid.add(createMutedLabel("Doc:"), 0, 3);
        detailsGrid.add(ruleDocLabel, 1, 3);

        Label rulesHeader = new Label("Constraints & Properties");
        rulesHeader.getStyleClass().add("section-label");

        rulesListContainer = new VBox(5);
        ScrollPane rulesScroll = new ScrollPane(rulesListContainer);
        rulesScroll.setFitToWidth(true);
        rulesScroll.getStyleClass().add("filters-scroll");
        VBox.setVgrow(rulesScroll, Priority.ALWAYS);

        HBox actionsBox = new HBox(8);
        actionsBox.setAlignment(Pos.CENTER_LEFT);

        copyFieldPathBtn = new Button("Copy path");
        copyFieldPathBtn.getStyleClass().add("btn");
        copyFieldPathBtn.setDisable(true);
        copyFieldPathBtn.setOnAction(_ -> {
            TreeItem<SchemaNode> sel = fieldsTreeTable.getSelectionModel().getSelectedItem();
            if (sel != null && sel.getValue() != null) {
                copyToClipboard(sel.getValue().path(), copyFieldPathBtn, "Copied!");
            }
        });

        filterByThisBtn = new Button("Filter by this ▸");
        filterByThisBtn.setId("filterByThisBtn");
        filterByThisBtn.getStyleClass().addAll("btn", "btn-primary");
        filterByThisBtn.setDisable(true);
        filterByThisBtn.setOnAction(_ -> {
            TreeItem<SchemaNode> sel = fieldsTreeTable.getSelectionModel().getSelectedItem();
            if (sel != null && sel.getValue() != null && onFilterByPath != null) {
                onFilterByPath.accept(sel.getValue().path());
            }
        });

        actionsBox.getChildren().addAll(copyFieldPathBtn, filterByThisBtn);

        rulesDetailPanel.getChildren().addAll(
                detailsTitle, rulePathLabel, detailsGrid, new Separator(),
                rulesHeader, rulesScroll, actionsBox
        );

        SplitPane splitPane = new SplitPane(leftBox, rulesDetailPanel);
        splitPane.setDividerPositions(0.64);
        fieldsView = splitPane;
    }

    private void updateFieldsView(AvroFileInfo info) {
        this.cachedRootNode = SchemaCatalog.tree(info.schema());
        this.totalFieldCount = countTreeNodes(cachedRootNode);
        fieldsBtn.setText("Fields (" + totalFieldCount + ")");
        fieldsTreeTable.setRoot(cachedRootNode != null ? buildTreeItem(cachedRootNode) : null);
        fieldsFilterField.clear();
        updateFieldsMatchCount(totalFieldCount, "");
        clearNodeDetails();
    }

    private static int countTreeNodes(SchemaNode node) {
        if (node == null) return 0;
        int count = node.path().isEmpty() ? 0 : 1;
        for (SchemaNode child : node.children()) {
            count += countTreeNodes(child);
        }
        return count;
    }

    private TreeItem<SchemaNode> buildTreeItem(SchemaNode node) {
        if (node == null) {
            return null;
        }
        TreeItem<SchemaNode> item = new TreeItem<>(node);
        item.setExpanded(node.depth() <= 1);
        for (SchemaNode child : node.children()) {
            TreeItem<SchemaNode> childItem = buildTreeItem(child);
            if (childItem != null) {
                item.getChildren().add(childItem);
            }
        }
        return item;
    }

    private void setTreeExpanded(TreeItem<SchemaNode> item, boolean expanded) {
        if (item == null || item.isLeaf()) return;
        item.setExpanded(expanded);
        for (TreeItem<SchemaNode> child : item.getChildren()) {
            setTreeExpanded(child, expanded);
        }
    }

    private void filterFields(String query) {
        if (cachedRootNode == null) return;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            fieldsTreeTable.setRoot(buildTreeItem(cachedRootNode));
            updateFieldsMatchCount(totalFieldCount, "");
            return;
        }

        int[] matchCounter = {0};
        TreeItem<SchemaNode> filteredRoot = filterNodeRecursive(cachedRootNode, q, matchCounter);
        if (filteredRoot != null) {
            filteredRoot.setExpanded(true);
            fieldsTreeTable.setRoot(filteredRoot);
            updateFieldsMatchCount(matchCounter[0], q);
        } else {
            fieldsTreeTable.setRoot(new TreeItem<>(new SchemaNode(
                    "No matches", "", 0, null, "", false, null, null, List.of(), List.of(), false, null)));
            updateFieldsMatchCount(0, q);
        }
    }

    private void updateFieldsMatchCount(int matched, String query) {
        if (fieldsMatchCountLabel == null) return;
        if (query == null || query.isEmpty()) {
            fieldsMatchCountLabel.setText(totalFieldCount + " fields");
        } else {
            fieldsMatchCountLabel.setText(matched + " / " + totalFieldCount);
        }
    }

    private TreeItem<SchemaNode> filterNodeRecursive(SchemaNode node, String query, int[] matchCounter) {
        boolean isRoot = node.path().isEmpty();
        boolean matchesSelf = !isRoot && (node.name().toLowerCase(Locale.ROOT).contains(query)
                || node.path().toLowerCase(Locale.ROOT).contains(query)
                || node.typeDisplay().toLowerCase(Locale.ROOT).contains(query));
        if (matchesSelf) {
            matchCounter[0]++;
        }

        List<TreeItem<SchemaNode>> matchingChildren = new ArrayList<>();
        for (SchemaNode child : node.children()) {
            TreeItem<SchemaNode> filteredChild = filterNodeRecursive(child, query, matchCounter);
            if (filteredChild != null) {
                matchingChildren.add(filteredChild);
            }
        }

        if (isRoot && matchingChildren.isEmpty()) {
            return null;
        }
        if (matchesSelf || !matchingChildren.isEmpty()) {
            TreeItem<SchemaNode> item = new TreeItem<>(node);
            item.getChildren().addAll(matchingChildren);
            item.setExpanded(true);
            return item;
        }
        return null;
    }

    private void displayNodeDetails(SchemaNode node) {
        rulePathLabel.setText(node.path().isEmpty() ? node.name() : node.path());
        ruleTypeLabel.setText(node.typeDisplay());
        ruleRequiredLabel.setText(node.nullable() ? "No (nullable)" : "Yes (required)");
        ruleDefaultLabel.setText(node.defaultValue() != null ? node.defaultValue() : "—");
        ruleDocLabel.setText(node.doc() != null && !node.doc().isBlank() ? node.doc() : "—");

        rulesListContainer.getChildren().clear();
        List<FieldRule> extraRules = node.rules().stream()
                .filter(r -> !DETAIL_GRID_RULE_LABELS.contains(r.label()))
                .toList();

        if (extraRules.isEmpty()) {
            Label noRulesLabel = new Label("No extra constraints");
            noRulesLabel.getStyleClass().add("caption");
            rulesListContainer.getChildren().add(noRulesLabel);
        } else {
            for (FieldRule rule : extraRules) {
                VBox ruleRow = new VBox(2);
                Label labelText = new Label(rule.label());
                labelText.getStyleClass().addAll("caption", "strong");

                Label valText = new Label(rule.value());
                valText.getStyleClass().add("caption");
                valText.setWrapText(true);

                ruleRow.getChildren().addAll(labelText, valText);
                rulesListContainer.getChildren().add(ruleRow);
            }
        }

        copyFieldPathBtn.setDisable(node.path().isEmpty());
        filterByThisBtn.setDisable(node.path().isEmpty());
    }

    private void clearNodeDetails() {
        rulePathLabel.setText("Select a field");
        ruleTypeLabel.setText("—");
        ruleRequiredLabel.setText("—");
        ruleDefaultLabel.setText("—");
        ruleDocLabel.setText("—");
        rulesListContainer.getChildren().clear();
        copyFieldPathBtn.setDisable(true);
        filterByThisBtn.setDisable(true);
    }

    // ---------------- Section 2: Schema JSON ----------------

    private void createSchemaView() {
        BorderPane pane = new BorderPane();

        HBox toolBar = new HBox(8);
        toolBar.setAlignment(Pos.CENTER_LEFT);
        toolBar.setPadding(new Insets(6, 0, 8, 0));

        schemaSearchField = new TextField();
        schemaSearchField.setId("schemaSearchField");
        schemaSearchField.setPromptText("Find in schema…");
        schemaSearchField.setPrefWidth(210);
        schemaSearchField.textProperty().addListener((_, _, _) -> recomputeSchemaMatches(true));
        schemaSearchField.setOnAction(_ -> navigateSchemaMatch(1));

        Button findPrevBtn = new Button("‹");
        findPrevBtn.getStyleClass().addAll("btn", "btn-icon");
        findPrevBtn.setTooltip(new Tooltip("Previous match"));
        findPrevBtn.setOnAction(_ -> navigateSchemaMatch(-1));

        Button findNextBtn = new Button("›");
        findNextBtn.getStyleClass().addAll("btn", "btn-icon");
        findNextBtn.setTooltip(new Tooltip("Next match"));
        findNextBtn.setOnAction(_ -> navigateSchemaMatch(1));

        schemaMatchLabel = new Label();
        schemaMatchLabel.setId("schemaMatchLabel");
        schemaMatchLabel.getStyleClass().add("caption");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        compactJsonToggle = new ToggleButton("Compact");
        compactJsonToggle.setId("compactJsonToggle");
        compactJsonToggle.getStyleClass().add("btn");
        compactJsonToggle.setOnAction(_ -> refreshSchemaText());

        copySchemaBtn = new Button("Copy schema");
        copySchemaBtn.getStyleClass().add("btn");
        copySchemaBtn.setOnAction(_ -> {
            if (currentInfo != null) {
                boolean pretty = !compactJsonToggle.isSelected();
                copyToClipboard(formatSchemaJson(currentInfo.schema(), pretty), copySchemaBtn, "Copied!");
            }
        });

        saveSchemaBtn = new Button("Save .avsc…");
        saveSchemaBtn.getStyleClass().add("btn");
        saveSchemaBtn.setOnAction(_ -> handleSaveSchema());

        toolBar.getChildren().addAll(
                schemaSearchField, findPrevBtn, findNextBtn, schemaMatchLabel,
                spacer, compactJsonToggle, copySchemaBtn, saveSchemaBtn
        );
        pane.setTop(toolBar);

        schemaTextArea = new TextArea();
        schemaTextArea.setEditable(false);
        schemaTextArea.setWrapText(false);
        schemaTextArea.getStyleClass().add("code-area");

        pane.setCenter(schemaTextArea);
        schemaView = pane;
    }

    private void updateSchemaView(AvroFileInfo ignored) {
        if (compactJsonToggle != null) {
            compactJsonToggle.setSelected(false);
        }
        schemaSearchField.clear();
        refreshSchemaText();
    }

    private void refreshSchemaText() {
        if (currentInfo == null) return;
        boolean pretty = compactJsonToggle == null || !compactJsonToggle.isSelected();
        schemaTextArea.setText(formatSchemaJson(currentInfo.schema(), pretty));
        recomputeSchemaMatches(true);
    }

    private static String formatSchemaJson(Schema schema, boolean pretty) {
        return SchemaFormatter.format(pretty ? "json/pretty" : "json/inline", schema);
    }

    private void recomputeSchemaMatches(boolean jumpToFirst) {
        schemaMatchOffsets.clear();
        currentSchemaMatchIdx = -1;

        String query = schemaSearchField.getText();
        if (query == null || query.isBlank()) {
            schemaMatchLabel.setText("");
            return;
        }

        String text = schemaTextArea.getText().toLowerCase(Locale.ROOT);
        String needle = query.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int idx = text.indexOf(needle, from);
            if (idx < 0) break;
            schemaMatchOffsets.add(idx);
            from = idx + Math.max(1, needle.length());
        }

        if (schemaMatchOffsets.isEmpty()) {
            schemaMatchLabel.setText("0 matches");
            return;
        }

        if (jumpToFirst) {
            currentSchemaMatchIdx = 0;
            highlightCurrentSchemaMatch(query.length());
        } else {
            schemaMatchLabel.setText(schemaMatchOffsets.size() + " matches");
        }
    }

    private void navigateSchemaMatch(int delta) {
        if (schemaMatchOffsets.isEmpty()) {
            recomputeSchemaMatches(true);
            return;
        }
        String query = schemaSearchField.getText();
        if (query == null || query.isBlank()) return;

        currentSchemaMatchIdx = Math.floorMod(currentSchemaMatchIdx + delta, schemaMatchOffsets.size());
        highlightCurrentSchemaMatch(query.length());
    }

    private void highlightCurrentSchemaMatch(int queryLength) {
        int pos = schemaMatchOffsets.get(currentSchemaMatchIdx);
        schemaTextArea.selectRange(pos, pos + queryLength);
        schemaMatchLabel.setText((currentSchemaMatchIdx + 1) + " of " + schemaMatchOffsets.size());
    }

    private void handleSaveSchema() {
        if (currentInfo == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save Avro Schema");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Avro Schema (*.avsc)", "*.avsc"));
        String defaultName = currentInfo.fileName().replace(".avro", "") + ".avsc";
        chooser.setInitialFileName(defaultName);
        preferences.getLastDirectory().ifPresent(dir -> chooser.setInitialDirectory(dir.toFile()));

        File target = chooser.showSaveDialog(stage);
        if (target != null) {
            preferences.setLastDirectory(target.toPath().getParent());
            try {
                String json = formatSchemaJson(currentInfo.schema(), true);
                AtomicFileWriter.write(target.toPath(), tmp -> Files.writeString(tmp, json));
            } catch (Exception e) {
                errorHandler.accept("Failed to save schema file", e);
            }
        }
    }

    // ---------------- Section 3: Metadata Table ----------------

    private void createMetadataView() {
        BorderPane pane = new BorderPane();

        HBox toolBar = new HBox(8);
        toolBar.setAlignment(Pos.CENTER_LEFT);
        toolBar.setPadding(new Insets(6, 0, 8, 0));

        showSystemKeysCheckBox = new CheckBox("Show system keys (avro.*)");
        showSystemKeysCheckBox.setId("showSystemKeysCheckBox");
        showSystemKeysCheckBox.setSelected(false);
        showSystemKeysCheckBox.setOnAction(_ -> updateMetadataTableContent());

        toolBar.getChildren().add(showSystemKeysCheckBox);
        pane.setTop(toolBar);

        metadataTable = new TableView<>();
        metadataTable.getStyleClass().add("table-view");
        metadataTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        VBox placeholder = new VBox(4);
        placeholder.getStyleClass().add("empty-state");
        Label pTitle = new Label("No custom metadata keys");
        pTitle.getStyleClass().add("empty-state-title");
        Label pSub = new Label("Enable 'Show system keys (avro.*)' to inspect container headers");
        pSub.getStyleClass().add("empty-state-subtitle");
        placeholder.getChildren().addAll(pTitle, pSub);
        metadataTable.setPlaceholder(placeholder);

        TableColumn<Map.Entry<String, String>, String> keyCol = new TableColumn<>("Key");
        keyCol.setPrefWidth(220);
        keyCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(param.getValue().getKey()));

        TableColumn<Map.Entry<String, String>, String> valCol = new TableColumn<>("Value");
        valCol.setPrefWidth(480);
        valCol.setCellValueFactory(param -> new ReadOnlyStringWrapper(
                TableViewWindow.formatCellPreview(param.getValue().getValue())));

        metadataTable.getColumns().addAll(List.of(keyCol, valCol));

        ContextMenu menu = new ContextMenu();
        MenuItem copyKeyItem = new MenuItem("Copy Key");
        copyKeyItem.setOnAction(_ -> {
            Map.Entry<String, String> sel = metadataTable.getSelectionModel().getSelectedItem();
            if (sel != null) copyToClipboard(sel.getKey(), null, null);
        });
        MenuItem copyValItem = new MenuItem("Copy Full Value");
        copyValItem.setOnAction(_ -> {
            Map.Entry<String, String> sel = metadataTable.getSelectionModel().getSelectedItem();
            if (sel != null) copyToClipboard(sel.getValue(), null, null);
        });
        menu.getItems().addAll(copyKeyItem, copyValItem);
        metadataTable.setContextMenu(menu);

        pane.setCenter(metadataTable);
        metadataView = pane;
    }

    private void updateMetadataView(AvroFileInfo info) {
        long customCount = info.metadata().keySet().stream()
                .filter(k -> !k.startsWith("avro."))
                .count();
        metadataBtn.setText("Metadata (" + customCount + ")");
        updateMetadataTableContent();
    }

    private void updateMetadataTableContent() {
        if (currentInfo == null) return;
        boolean showSystem = showSystemKeysCheckBox.isSelected();

        List<Map.Entry<String, String>> items = new ArrayList<>();
        for (Map.Entry<String, String> e : currentInfo.metadata().entrySet()) {
            if (!showSystem && e.getKey().startsWith("avro.")) {
                continue;
            }
            items.add(e);
        }
        metadataTable.setItems(FXCollections.observableArrayList(items));
    }

    // ---------------- Overview & Async Row Counting ----------------

    private void updateOverview(AvroFileInfo info) {
        fileNameLabel.setText(info.fileName());
        filePathLabel.setText(info.path().toString());
        sizeLabel.setText(info.formattedSize());
        codecLabel.setText("codec: " + info.codec());
        modifiedLabel.setText(PresentationFormatter.formatDateTime(info.lastModified().toInstant()));

        String sName = info.schema().getFullName();
        if (sName == null || sName.isBlank()) {
            sName = info.schema().getName();
        }
        schemaNameLabel.setText(sName != null ? sName : "Anonymous");

        var paths = SchemaCatalog.paths(info.schema());
        var tree = SchemaCatalog.tree(info.schema());
        int topLevel = tree != null ? tree.children().size() : 0;
        int total = paths.size();
        int maxDepth = paths.stream().mapToInt(SchemaNode::depth).max().orElse(0);

        schemaStatsLabel.setText("· " + topLevel + " top-level · " + total + " paths · depth " + maxDepth);
    }

    private void triggerRowCount(Supplier<OptionalLong> knownCountSupplier, Callable<Long> countSupplier) {
        long reqId = countRequestSeq.incrementAndGet();

        OptionalLong known = knownCountSupplier.get();
        if (known.isPresent()) {
            rowsLabel.setText(PresentationFormatter.formatCount(known.getAsLong()) + " rows");
            rowsSpinner.setVisible(false);
            rowsSpinner.setManaged(false);
            return;
        }

        rowsLabel.setText("counting…");
        rowsSpinner.setVisible(true);
        rowsSpinner.setManaged(true);

        Thread.ofVirtual().name("file-info-row-counter").start(() -> {
            try {
                long count = countSupplier.call();
                Platform.runLater(() -> {
                    if (countRequestSeq.get() != reqId) return;
                    rowsLabel.setText(PresentationFormatter.formatCount(count) + " rows");
                    rowsSpinner.setVisible(false);
                    rowsSpinner.setManaged(false);
                });
            } catch (Exception ignored) {
                Platform.runLater(() -> {
                    if (countRequestSeq.get() != reqId) return;
                    rowsLabel.setText("rows: unknown");
                    rowsSpinner.setVisible(false);
                    rowsSpinner.setManaged(false);
                });
            }
        });
    }

    // ---------------- Utilities ----------------

    private Label createMutedLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("muted");
        return l;
    }

    private void copyToClipboard(String text, Button triggerBtn, String feedbackText) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text != null ? text : "");
        Clipboard.getSystemClipboard().setContent(content);

        if (triggerBtn != null && feedbackText != null) {
            String original = triggerBtn.getText();
            triggerBtn.setText(feedbackText);
            triggerBtn.setDisable(true);
            PauseTransition pause = new PauseTransition(Duration.seconds(1.2));
            pause.setOnFinished(_ -> {
                triggerBtn.setText(original);
                triggerBtn.setDisable(false);
            });
            pause.play();
        }
    }
}
