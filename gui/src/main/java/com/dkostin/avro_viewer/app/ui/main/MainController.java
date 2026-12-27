package com.dkostin.avro_viewer.app.ui.main;

import com.dkostin.avro_viewer.app.domain.model.*;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.AvroFileInfo;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.service.api.ExportFacade;
import com.dkostin.avro_viewer.app.service.api.FileLoader;
import com.dkostin.avro_viewer.app.service.api.PageNavigator;
import com.dkostin.avro_viewer.app.service.api.SearchFacade;
import com.dkostin.avro_viewer.app.ui.Theme;
import com.dkostin.avro_viewer.app.ui.component.*;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import com.dkostin.avro_viewer.app.ui.config.AppPreferences;
import com.dkostin.avro_viewer.app.ui.control.FxStreamBatcher;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.apache.avro.Schema;

import java.io.File;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Minimalist, streaming-first MainController:
 * - Zero synchronous Avro disk I/O on the JavaFX Application Thread
 * - Sequential progressive batch streaming into TableView
 * - Clean filter reset whenever a new Avro file is opened
 * - Generation-fenced cancellation preventing concurrent file read races
 */
public class MainController {

    private static final int MAX_RESULTS_LIMIT = 100_000;

    private final FileLoader fileLoader;
    private final PageNavigator pageNavigator;
    private final SearchFacade searchFacade;
    private final ExportFacade exportFacade;
    private final RowViewWindow rowViewWindow;
    private final AppPreferences preferences;

    private final ExecutorService ioExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicLong operationSeq = new AtomicLong(0);
    private final AtomicLong countSeq = new AtomicLong(0);
    private final AtomicReference<AtomicBoolean> activeCancelFlag = new AtomicReference<>(new AtomicBoolean(false));
    private volatile SearchControl activeSearchControl;
    private volatile Future<?> activeCountFuture;
    private volatile boolean operationActive = false;
    private volatile boolean searchRunning = false;
    private volatile boolean jsonExportRunning = false;
    private volatile Future<?> activeJsonExportFuture;
    private volatile Runnable activeJsonExportCancelCleanup;
    private final AtomicBoolean jsonExportCancelled = new AtomicBoolean(false);
    private Stage jsonExportProgressStage;
    private boolean updatingMaxResultsFromText = false;

    @FXML private Button openBtn;
    @FXML private Button reloadBtn;
    @FXML private HBox fileBadgeBox;
    @FXML private Label fileNameBadge;
    @FXML private Label fileMetaBadge;
    @FXML private Button exportJsonBtn;
    @FXML private Button exportCsvBtn;
    @FXML private ToggleButton themeToggle;

    @FXML private Button toggleFiltersBtn;
    @FXML private Label activeFiltersBadge;
    @FXML private ToggleButton builderModeBtn;
    @FXML private ToggleButton exprModeBtn;
    @FXML private Button addGroupBtn;
    @FXML private TextField maxResultsField;
    @FXML private Button copyCliBtn;
    @FXML private Button clearBtn;
    @FXML private Button applyBtn;
    @FXML private ScrollPane filtersBody;
    @FXML private VBox filtersBox;

    @FXML private TableView<Map<String, Object>> table;
    @FXML private Button prevBtn;
    @FXML private HBox pageJumpBox;
    @FXML private TextField pageInputField;
    @FXML private Label pageTotalLabel;
    @FXML private Label pageLabel;
    @FXML private Button nextMatchesBtn;
    @FXML private Button nextBtn;
    @FXML private ComboBox<Integer> pageSizeCombo;
    @FXML private ProgressBar searchProgressBar;
    @FXML private Label statusLabel;

    private FiltersUi filtersUi;
    private TableViewWindow tableViewWindow;
    private ToggleGroup filterModeGroup;
    private final IntegerProperty maxResultsProperty = new SimpleIntegerProperty();
    private int lastSearchResultCount = -1;
    private long lastSearchMatchOffset = 0;
    private long lastSearchScannedOffset = 0;
    private SearchRequest lastSearchRequest;
    private boolean lastSearchHasMore = false;
    private String cachedCodec;
    private Scene scene;
    private ExportPreviewDialog exportPreviewDialog;
    private final FileInfoWindow fileInfoWindow;
    private boolean filtersExpanded = true;
    private boolean updatingPageSizeCombo = false;
    private BiConsumer<String, Throwable> errorHandler = ErrorAlert::showError;

    public MainController(AppContext ctx) {
        this.fileLoader = ctx.fileLoader();
        this.pageNavigator = ctx.pageNavigator();
        this.searchFacade = ctx.searchFacade();
        this.exportFacade = ctx.exportFacade();
        this.rowViewWindow = ctx.jsonWindow();
        this.preferences = ctx.preferences();
        this.fileInfoWindow = new FileInfoWindow(this.preferences);
    }

    public void setErrorHandler(BiConsumer<String, Throwable> errorHandler) {
        this.errorHandler = Objects.requireNonNull(errorHandler, "errorHandler");
    }

    public boolean isOperationRunning() {
        return operationActive;
    }

    public FiltersUi getFiltersUi() {
        return filtersUi;
    }

    public TableView<Map<String, Object>> getTable() {
        return table;
    }

    public boolean isDarkTheme() {
        return themeToggle != null && themeToggle.isSelected();
    }

    public void initTheme(Scene scene) {
        this.scene = scene;

        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.O, KeyCombination.SHORTCUT_DOWN),
                this::onOpenFile
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.I, KeyCombination.SHORTCUT_DOWN),
                this::onFileInfo
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F, KeyCombination.SHORTCUT_DOWN),
                () -> setFiltersExpanded(true)
        );
        scene.getAccelerators().put(
                new KeyCodeCombination(KeyCode.F5),
                this::onReloadFile
        );

        configureDragAndDrop(scene);

        boolean dark = preferences.isDarkTheme();
        themeToggle.setSelected(dark);
        themeToggle.setText(dark ? "☾" : "☀");
        themeToggle.setTooltip(new Tooltip("Toggle Light / Dark theme"));
        applyTheme(dark);
    }

    @FXML
    private void initialize() {
        this.filtersUi = new FiltersUi(filtersBox);
        this.filtersUi.setOnApply(() -> onApplyFilters(null));
        this.filtersUi.setOnFilterChanged(this::updateActiveFiltersBadge);

        initFilterModeGroup();
        initPageInputField();

        this.tableViewWindow = new TableViewWindow(table, rowViewWindow);
        this.tableViewWindow.setCellFilterHandler(this::handleQuickFilterByCell);
        this.tableViewWindow.setPlaceholderText(
                "No Avro file open",
                "Click Open… (Shortcut+O) or drop an .avro file here"
        );

        initPageSizeCombo();
        bindMaxResultsField();
        initFileBadgeAccessibility();
        filtersUi.clearFilters();
        updatePageLabel();
        statusLabel.setText("Ready");
        updateActiveFiltersBadge();
        updateControls();
    }

    private void initFileBadgeAccessibility() {
        if (fileBadgeBox == null) return;
        Tooltip.install(fileBadgeBox, new Tooltip("File Info, schema & metadata (Shortcut+I)"));
        fileBadgeBox.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
                onFileInfo();
                e.consume();
            }
        });
    }

    private void initFilterModeGroup() {
        if (builderModeBtn == null || exprModeBtn == null) return;
        filterModeGroup = new ToggleGroup();
        builderModeBtn.setToggleGroup(filterModeGroup);
        exprModeBtn.setToggleGroup(filterModeGroup);
        builderModeBtn.setSelected(true);
        filterModeGroup.selectedToggleProperty().addListener((_, oldToggle, newToggle) -> {
            if (newToggle == null && oldToggle != null) {
                oldToggle.setSelected(true);
            }
        });
    }

    private void initPageInputField() {
        if (pageInputField == null) return;
        pageInputField.textProperty().addListener((_, _, newV) -> {
            if (newV != null && !newV.matches("\\d*")) {
                pageInputField.setText(newV.replaceAll("[^\\d]", ""));
            }
        });
        pageInputField.focusedProperty().addListener((_, _, focused) -> {
            if (!focused && fileLoader.isFileOpen() && !searchFacade.isSearchMode()) {
                pageInputField.setText(String.valueOf(pageNavigator.getPageIndex() + 1));
            }
        });
    }

    private void initPageSizeCombo() {
        pageSizeCombo.getItems().setAll(25, 50, 100, 200, 500);
        updatingPageSizeCombo = true;
        try {
            pageSizeCombo.setValue(pageNavigator.getPageSize());
        } finally {
            updatingPageSizeCombo = false;
        }
        pageSizeCombo.setOnAction(_ -> {
            if (!updatingPageSizeCombo) {
                onPageSizeChanged();
            }
        });
    }

    private void bindMaxResultsField() {
        int defaultMax = searchFacade.getDefaultMaxResults();
        maxResultsProperty.set(defaultMax);
        TextFormatter<String> formatter = new TextFormatter<>(change -> {
            String next = change.getControlNewText();
            if (next.isEmpty()) {
                return change;
            }
            if (!next.matches("\\d*")) {
                return null;
            }
            try {
                int parsed = Integer.parseInt(next);
                if (parsed > MAX_RESULTS_LIMIT) {
                    String clamped = String.valueOf(MAX_RESULTS_LIMIT);
                    change.setRange(0, change.getControlText().length());
                    change.setText(clamped);
                    change.selectRange(clamped.length(), clamped.length());
                    statusLabel.setText("Max results clamped to " + MAX_RESULTS_LIMIT);
                    return change;
                }
            } catch (NumberFormatException ignored) {
                String clamped = String.valueOf(MAX_RESULTS_LIMIT);
                change.setRange(0, change.getControlText().length());
                change.setText(clamped);
                change.selectRange(clamped.length(), clamped.length());
                statusLabel.setText("Max results clamped to " + MAX_RESULTS_LIMIT);
                return change;
            }
            return change;
        });
        maxResultsField.setTextFormatter(formatter);
        maxResultsField.setText(String.valueOf(defaultMax));
        maxResultsField.textProperty().addListener((_, _, newV) -> {
            if (newV != null && !newV.isEmpty()) {
                try {
                    int parsed = Integer.parseInt(newV);
                    if (parsed >= 1) {
                        updatingMaxResultsFromText = true;
                        try {
                            maxResultsProperty.set(Math.min(MAX_RESULTS_LIMIT, parsed));
                        } finally {
                            updatingMaxResultsFromText = false;
                        }
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        });
        maxResultsField.focusedProperty().addListener((_, _, focused) -> {
            if (!focused) {
                normalizeMaxResultsField();
            }
        });
        maxResultsField.setOnAction(_ -> normalizeMaxResultsField());
        maxResultsProperty.addListener((_, _, newVal) -> {
            if (updatingMaxResultsFromText) {
                return;
            }
            String desired = String.valueOf(newVal.intValue());
            if (!desired.equals(maxResultsField.getText())) {
                maxResultsField.setText(desired);
            }
        });
    }

    private void configureDragAndDrop(Scene targetScene) {
        targetScene.setOnDragOver(event -> {
            Dragboard db = event.getDragboard();
            if (db.hasFiles() && db.getFiles().stream().anyMatch(f -> f.getName().toLowerCase(Locale.ROOT).endsWith(".avro"))) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        targetScene.setOnDragDropped(event -> {
            Dragboard db = event.getDragboard();
            boolean success = false;
            if (db.hasFiles()) {
                Optional<File> avro = db.getFiles().stream()
                        .filter(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".avro"))
                        .findFirst();
                if (avro.isPresent()) {
                    openFilePath(avro.get().toPath());
                    success = true;
                }
            }
            event.setDropCompleted(success);
            event.consume();
        });
    }

    // ---------------------------
    // Theme & Filter Bar Toggle
    // ---------------------------

    @FXML
    private void onThemeToggle() {
        if (scene == null) return;
        boolean dark = themeToggle.isSelected();
        themeToggle.setText(dark ? "☾" : "☀");
        preferences.setDarkTheme(dark);
        applyTheme(dark);
    }

    @FXML
    private void onFilterModeToggle() {
        if (filtersUi == null || builderModeBtn == null || exprModeBtn == null) return;
        boolean wantExpr = exprModeBtn.isSelected();
        if (!filtersUi.setExpressionMode(wantExpr)) {
            exprModeBtn.setSelected(true);
            statusLabel.setText("Fix filter expression syntax before switching to Builder");
            return;
        }
        setFiltersExpanded(true);
        syncFilterModeToolbar();
    }

    private void syncFilterModeToolbar() {
        boolean expr = filtersUi != null && filtersUi.isExpressionMode();
        if (builderModeBtn != null) builderModeBtn.setSelected(!expr);
        if (exprModeBtn != null) exprModeBtn.setSelected(expr);
        if (addGroupBtn != null) {
            addGroupBtn.setVisible(!expr);
            addGroupBtn.setManaged(!expr);
        }
    }

    private void applyTheme(boolean darkSelected) {
        if (scene == null) return;
        Theme t = darkSelected ? Theme.DARK : Theme.LIGHT;
        var baseUrl = getClass().getResource(Theme.BASE.getCssPath());
        var themeUrl = getClass().getResource(t.getCssPath());
        if (baseUrl != null && themeUrl != null) {
            scene.getStylesheets().setAll(baseUrl.toExternalForm(), themeUrl.toExternalForm());
        }
        rowViewWindow.syncStyles(scene.getStylesheets());
        fileInfoWindow.syncStyles(scene.getStylesheets());
    }

    @FXML
    private void onToggleFilters() {
        setFiltersExpanded(!filtersExpanded);
    }

    private void setFiltersExpanded(boolean expanded) {
        this.filtersExpanded = expanded;
        if (filtersBody != null) {
            filtersBody.setVisible(expanded);
            filtersBody.setManaged(expanded);
        }
        if (toggleFiltersBtn != null) {
            toggleFiltersBtn.setText(expanded ? "▾ Filters" : "▸ Filters");
        }
    }

    private void updateActiveFiltersBadge() {
        if (activeFiltersBadge == null || filtersUi == null) return;
        int count = filtersUi.countConfiguredRows();
        if (count > 0) {
            activeFiltersBadge.setText(count + " active");
            activeFiltersBadge.setVisible(true);
            activeFiltersBadge.setManaged(true);
        } else {
            activeFiltersBadge.setVisible(false);
            activeFiltersBadge.setManaged(false);
        }
    }

    // ---------------------------
    // File Operations (Async + Progressive)
    // ---------------------------

    @FXML
    private void onFileInfo() {
        if (!fileLoader.isFileOpen()) return;
        Path current = fileLoader.getCurrentFile();
        ioExecutor.submit(() -> {
            try {
                AvroFileInfo info = fileLoader.getFileInfo();
                Platform.runLater(() -> {
                    if (!Objects.equals(fileLoader.getCurrentFile(), current) || table.getScene() == null) {
                        return;
                    }
                    fileInfoWindow.show(
                            table.getScene(),
                            info,
                            pageNavigator::totalRecords,
                            () -> fileLoader.countRecords(current),
                            path -> {
                                setFiltersExpanded(true);
                                filtersUi.addFilterFor(path);
                            }
                    );
                });
            } catch (Exception ex) {
                Platform.runLater(() -> reportError("Failed to display file info", ex));
            }
        });
    }

    @FXML
    private void onOpenFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Open .avro file");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Avro files (*.avro)", "*.avro"));
        Path current = fileLoader.getCurrentFile();
        Path initialDir = current != null && current.getParent() != null
                ? current.getParent()
                : preferences.getLastDirectory().orElse(null);
        if (initialDir != null && Files.isDirectory(initialDir)) {
            fc.setInitialDirectory(initialDir.toFile());
        }

        File file = fc.showOpenDialog(table.getScene().getWindow());
        if (file == null) return;

        preferences.setLastDirectory(file.toPath().getParent());
        openFilePath(file.toPath());
    }

    /**
     * Opens the specified Avro file asynchronously with progressive streaming,
     * immediately cancelling any prior file read/search and resetting all filters cleanly.
     */
    public void openFilePath(Path filePath) {
        Objects.requireNonNull(filePath, "filePath");
        Path normalizedPath = filePath.toAbsolutePath().normalize();
        String fileName = normalizedPath.getFileName() != null ? normalizedPath.getFileName().toString() : normalizedPath.toString();

        // 1. Cancel any running read, search, or count task
        long opId = beginNewOperation(false);
        countSeq.incrementAndGet();

        // 2. Immediately clean & reset filters, inspector, and UI state for the new file
        filtersUi.resetForSchema(null);
        maxResultsProperty.set(searchFacade.getDefaultMaxResults());
        resetSearchPagination();
        cachedCodec = null;
        rowViewWindow.closeIfOpen();
        if (exportPreviewDialog != null) {
            exportPreviewDialog.closeIfOpen();
        }

        tableViewWindow.prepareForStream(null, 0, "Opening " + fileName + "…");
        updateWindowTitle(fileName + " — Avro Viewer");
        updateFileBadge(fileName, "loading…");
        statusLabel.setText("Opening " + fileName + "…");
        setStreamingProgress(true, ProgressIndicator.INDETERMINATE_PROGRESS);
        updateControls();

        AtomicBoolean cancelFlag = activeCancelFlag.get();
        AtomicBoolean schemaApplied = new AtomicBoolean(false);
        FxStreamBatcher batcher = new FxStreamBatcher(
                () -> isCurrentOp(opId),
                chunk -> tableViewWindow.appendRows(chunk)
        );

        ioExecutor.submit(() -> {
            try {
                Page page = fileLoader.openFileStreaming(
                        normalizedPath,
                        schema -> Platform.runLater(() -> {
                            if (!isCurrentOp(opId)) return;
                            if (schemaApplied.compareAndSet(false, true)) {
                                filtersUi.resetForSchema(schema);
                                tableViewWindow.prepareForStream(schema, 0, "Streaming records…");
                            }
                        }),
                        batcher::enqueue,
                        cancelFlag::get
                );

                batcher.complete(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (page.records().isEmpty()) {
                        tableViewWindow.setPlaceholderText("File has 0 records", fileName);
                    }
                    syncPageSizeCombo(pageNavigator.getPageSize());
                    updatePageLabel();
                    updateFileBadge(fileName, "counting rows…");
                    statusLabel.setText("Opened " + fileName + " (" + page.records().size() + " rows on page 1)");
                    updateControls();
                    triggerBackgroundRecordCount(normalizedPath, fileName, opId);
                });
            } catch (Exception ex) {
                batcher.fail(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (!isCancellation(ex)) {
                        fileInfoWindow.closeIfOpen();
                        reportError("Error opening file: " + normalizedPath, ex);
                        statusLabel.setText("Error opening file: " + fileName);
                    }
                    updateControls();
                });
            }
        });
    }

    @FXML
    private void onReloadFile() {
        if (!fileLoader.isFileOpen()) return;
        Path current = fileLoader.getCurrentFile();
        String fileName = current != null && current.getFileName() != null ? current.getFileName().toString() : "file";

        long opId = beginNewOperation(false);
        countSeq.incrementAndGet();
        resetSearchPagination();
        cachedCodec = null;
        filtersUi.clearFilters();

        tableViewWindow.prepareForStream(null, 0, "Reloading " + fileName + "…");
        statusLabel.setText("Reloading " + fileName + "…");
        setStreamingProgress(true, ProgressIndicator.INDETERMINATE_PROGRESS);
        updateControls();

        AtomicBoolean cancelFlag = activeCancelFlag.get();
        AtomicBoolean schemaApplied = new AtomicBoolean(false);
        FxStreamBatcher batcher = new FxStreamBatcher(
                () -> isCurrentOp(opId),
                chunk -> tableViewWindow.appendRows(chunk)
        );

        ioExecutor.submit(() -> {
            try {
                Page page = fileLoader.reloadFileStreaming(
                        schema -> Platform.runLater(() -> {
                            if (!isCurrentOp(opId)) return;
                            if (schemaApplied.compareAndSet(false, true)) {
                                filtersUi.resetForSchema(schema);
                                tableViewWindow.prepareForStream(schema, 0, "Streaming records…");
                            }
                        }),
                        batcher::enqueue,
                        cancelFlag::get
                );
                batcher.complete(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    updatePageLabel();
                    statusLabel.setText("Reloaded " + fileName + " (" + page.records().size() + " rows)");
                    updateControls();
                    triggerBackgroundRecordCount(current, fileName, opId);
                });
            } catch (Exception ex) {
                batcher.fail(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (!isCancellation(ex)) {
                        reportError("Error reloading file", ex);
                        statusLabel.setText("Reload failed");
                    }
                    updateControls();
                });
            }
        });
    }

    // ---------------------------
    // Filters & Streaming Search
    // ---------------------------

    @FXML
    private void onAddGroup(ActionEvent ignored) {
        setFiltersExpanded(true);
        filtersUi.addGroup();
    }

    @FXML
    private void onApplyFilters(ActionEvent ignored) {
        if (!fileLoader.isFileOpen()) {
            statusLabel.setText("Open an .avro file first");
            return;
        }

        if (searchRunning && activeSearchControl != null) {
            activeSearchControl.stopRequested().set(true);
            if (applyBtn != null) {
                applyBtn.setDisable(true);
            }
            statusLabel.setText("Stopping search…");
            return;
        }

        List<FilterGroup> groups;
        try {
            groups = filtersUi.getFilterGroups();
        } catch (IllegalArgumentException ex) {
            reportError("Invalid filter expression", ex);
            statusLabel.setText(ex.getMessage());
            return;
        }
        int max = safeMaxResults();

        SearchRequest request;
        try {
            request = searchFacade.prepareSearch(groups, max);
        } catch (InvalidFilterException ex) {
            reportError("Invalid filter criteria", ex);
            statusLabel.setText("Unknown field(s): " + String.join(", ", ex.getInvalidPaths()));
            return;
        } catch (Exception ex) {
            reportError("Failed to prepare search", ex);
            statusLabel.setText("Search preparation failed");
            return;
        }

        executeResumableSearch(request, 0L, 0L);
    }

    @FXML
    private void onLoadNextMatches() {
        if (!fileLoader.isFileOpen() || lastSearchRequest == null || !lastSearchHasMore || operationActive) {
            return;
        }
        long nextMatchOffset = lastSearchMatchOffset + Math.max(0, lastSearchResultCount);
        executeResumableSearch(lastSearchRequest, lastSearchScannedOffset, nextMatchOffset);
    }

    private void executeResumableSearch(SearchRequest request, long startRecord, long matchOffset) {
        int max = request.maxResults();
        long opId = beginNewOperation(true);
        AtomicBoolean stopRequested = new AtomicBoolean(false);
        AtomicBoolean cancelFlag = activeCancelFlag.get();

        SearchControl searchControl = new SearchControl(stopRequested, progress -> {
            Platform.runLater(() -> {
                if (!isCurrentOp(opId)) return;
                setStreamingProgress(true, progress.fraction() > 0 ? progress.fraction() : ProgressIndicator.INDETERMINATE_PROGRESS);
                String pct = progress.fraction() > 0
                        ? String.format(Locale.ROOT, " · %.0f%%", progress.fraction() * 100)
                        : "";
                statusLabel.setText(String.format(Locale.ROOT, "Scanned %s · matched %s%s",
                        PresentationFormatter.formatCount(progress.scanned()),
                        PresentationFormatter.formatCount(progress.matched()),
                        pct));
            });
        });
        this.activeSearchControl = searchControl;

        tableViewWindow.prepareForStream(request.schema(), matchOffset, "Searching records…");
        setSearchButtonRunning(true);
        setStreamingProgress(true, ProgressIndicator.INDETERMINATE_PROGRESS);
        statusLabel.setText("Searching…");
        updateControls();

        FxStreamBatcher batcher = new FxStreamBatcher(
                () -> isCurrentOp(opId),
                chunk -> tableViewWindow.appendRows(chunk)
        );

        ioExecutor.submit(() -> {
            try {
                SearchControl wrappedControl = new SearchControl(stopRequested, progress -> {
                    if (cancelFlag.get()) {
                        stopRequested.set(true);
                    }
                    searchControl.reportProgress(progress);
                });

                SearchResult result = searchFacade.executeSearchStreaming(
                        request,
                        startRecord,
                        _ -> {},
                        batch -> {
                            if (cancelFlag.get()) {
                                stopRequested.set(true);
                                return;
                            }
                            batcher.enqueue(batch);
                        },
                        wrappedControl
                );

                batcher.complete(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();

                    if (cancelFlag.get()) {
                        updateControls();
                        return;
                    }

                    boolean committed = searchFacade.commitSearch(request, result);
                    if (!committed) {
                        updateControls();
                        return;
                    }

                    if (result.records().isEmpty()) {
                        if (result.stopReason() == StopReason.USER_STOPPED) {
                            tableViewWindow.setPlaceholderText(
                                    "Search stopped",
                                    "Click Next to resume or Clear"
                            );
                        } else {
                            tableViewWindow.setPlaceholderText(
                                    startRecord > 0 ? "No more matching records" : "No matching records",
                                    startRecord > 0 ? "Reached end of file" : "Adjust filters or click Clear"
                            );
                        }
                    }

                    lastSearchRequest = request;
                    lastSearchMatchOffset = matchOffset;
                    lastSearchResultCount = result.records().size();
                    lastSearchScannedOffset = nextScannedOffset(startRecord, result);
                    lastSearchHasMore = result.stopReason() == StopReason.MAX_RESULTS
                            || result.stopReason() == StopReason.USER_STOPPED;

                    if (result.stopReason() == StopReason.USER_STOPPED) {
                        int pct = (int) Math.round(result.fractionScanned() * 100);
                        statusLabel.setText("Stopped" + (pct > 0 ? " at " + pct + "%" : "")
                                + " — " + PresentationFormatter.formatCount(lastSearchResultCount)
                                + " matches (scanned " + PresentationFormatter.formatCount(result.scanned()) + ")");
                    } else if (result.stopReason() == StopReason.MAX_RESULTS) {
                        statusLabel.setText("Matched " + PresentationFormatter.formatCount(lastSearchResultCount)
                                + " (limit " + max + ", scanned " + PresentationFormatter.formatCount(result.scanned()) + ")");
                    } else {
                        statusLabel.setText("Matched " + PresentationFormatter.formatCount(lastSearchResultCount)
                                + " of " + PresentationFormatter.formatCount(result.scanned()) + " scanned");
                    }
                    updatePageLabel();
                    updateControls();
                });
            } catch (Exception ex) {
                batcher.fail(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (!isCancellation(ex)) {
                        reportError("Search failed", ex);
                        statusLabel.setText("Search failed");
                    }
                    updateControls();
                });
            }
        });
    }

    @FXML
    private void onClearFilters(ActionEvent ignored) {
        filtersUi.clearFilters();
        resetSearchPagination();
        int defaultMax = searchFacade.getDefaultMaxResults();
        maxResultsProperty.set(defaultMax);
        if (maxResultsField != null) {
            String desired = String.valueOf(defaultMax);
            if (!desired.equals(maxResultsField.getText())) {
                maxResultsField.setText(desired);
            }
        }
        updateActiveFiltersBadge();

        if (!fileLoader.isFileOpen()) {
            long opId = beginNewOperation(false);
            finishOperation();
            statusLabel.setText("Ready");
            updatePageLabel();
            updateControls();
            return;
        }

        long opId = beginNewOperation(false);
        AtomicBoolean cancelFlag = activeCancelFlag.get();
        int pageSize = pageNavigator.getPageSize();
        tableViewWindow.prepareForStream(null, 0, "Loading page 1…");
        statusLabel.setText("Reloading page 1…");
        setStreamingProgress(true, ProgressIndicator.INDETERMINATE_PROGRESS);
        updateControls();

        FxStreamBatcher batcher = new FxStreamBatcher(
                () -> isCurrentOp(opId),
                chunk -> tableViewWindow.appendRows(chunk)
        );

        ioExecutor.submit(() -> {
            try {
                Page page = searchFacade.clearSearchStreaming(
                        schema -> Platform.runLater(() -> {
                            if (isCurrentOp(opId)) {
                                tableViewWindow.prepareForStream(schema, 0, "Streaming records…");
                            }
                        }),
                        batcher::enqueue,
                        cancelFlag::get
                );
                batcher.complete(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    updatePageLabel();
                    int count = page != null ? page.records().size() : 0;
                    statusLabel.setText("Cleared filters · " + count + " rows on page 1");
                    updateControls();
                });
            } catch (Exception ex) {
                batcher.fail(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (!isCancellation(ex)) {
                        reportError("Failed to reload after clearing filters", ex);
                        statusLabel.setText("Failed to clear filters");
                    }
                    updateControls();
                });
            }
        });
    }

    private void handleQuickFilterByCell(String fieldName, String value) {
        if (!fileLoader.isFileOpen()) return;
        setFiltersExpanded(true);
        if (value == null) {
            filtersUi.setSingleFilter(fieldName, MatchOperation.IS_NULL, null);
        } else {
            filtersUi.setSingleFilter(fieldName, MatchOperation.EQUALS, value);
        }
        onApplyFilters(null);
    }

    // ---------------------------
    // Paging (Async + Progressive)
    // ---------------------------

    @FXML
    private void onPrevPage() {
        if (!fileLoader.isFileOpen() || searchFacade.isSearchMode() || pageNavigator.getPageIndex() == 0) return;
        int targetIndex = pageNavigator.getPageIndex() - 1;
        streamBrowsePage("prev", targetIndex, (onSchema, onBatch, cancel) ->
                pageNavigator.prevPageStreaming(onSchema, onBatch, cancel));
    }

    @FXML
    private void onNextPage() {
        if (!fileLoader.isFileOpen() || searchFacade.isSearchMode() || !pageNavigator.hasNextPage()) return;
        int targetIndex = pageNavigator.getPageIndex() + 1;
        streamBrowsePage("next", targetIndex, (onSchema, onBatch, cancel) ->
                pageNavigator.nextPageStreaming(onSchema, onBatch, cancel));
    }

    @FXML
    private void onJumpToPage() {
        if (!fileLoader.isFileOpen() || searchFacade.isSearchMode() || operationActive || pageInputField == null) return;
        String raw = pageInputField.getText();
        if (raw == null || raw.isBlank()) {
            updatePageLabel();
            return;
        }
        int requestedPage;
        try {
            requestedPage = Math.max(1, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            OptionalInt total = pageNavigator.totalPages();
            requestedPage = total.isPresent() ? total.getAsInt() : 1;
        }
        OptionalInt total = pageNavigator.totalPages();
        if (total.isPresent()) {
            requestedPage = Math.min(requestedPage, Math.max(1, total.getAsInt()));
        }
        int targetIndex = requestedPage - 1;
        if (targetIndex == pageNavigator.getPageIndex()) {
            updatePageLabel();
            return;
        }
        streamBrowsePage("jump", targetIndex, (onSchema, onBatch, cancel) ->
                pageNavigator.goToPageStreaming(targetIndex, onSchema, onBatch, cancel));
    }

    private void onPageSizeChanged() {
        Integer newSize = pageSizeCombo.getValue();
        if (newSize == null) return;
        preferences.setPageSize(newSize);

        if (!fileLoader.isFileOpen()) {
            pageNavigator.setPageSize(newSize);
            return;
        }

        streamBrowsePage("resize", 0, (onSchema, onBatch, cancel) ->
                pageNavigator.changePageSizeStreaming(newSize, onSchema, onBatch, cancel));
    }

    @FXML
    private void onCopyCli() {
        if (!fileLoader.isFileOpen()) return;
        String expr;
        try {
            expr = filtersUi.getFilterExpression();
        } catch (IllegalArgumentException ex) {
            statusLabel.setText(ex.getMessage());
            return;
        }
        int max = safeMaxResults();
        String cmd = formatCliQueryCommand(fileLoader.getCurrentFile(), expr, max);

        ClipboardContent content = new ClipboardContent();
        content.putString(cmd);
        Clipboard.getSystemClipboard().setContent(content);
        statusLabel.setText("Copied CLI command to clipboard");

        if (copyCliBtn != null) {
            copyCliBtn.setText("Copied!");
            PauseTransition pause = new PauseTransition(Duration.seconds(1.2));
            pause.setOnFinished(_ -> copyCliBtn.setText("Copy CLI"));
            pause.play();
        }
    }

    /** Formats an equivalent {@code ./avroviewer query} CLI invocation for the active file and filters. */
    public static String formatCliQueryCommand(Path file, String whereExpression, int maxResults) {
        Objects.requireNonNull(file, "file");
        StringBuilder sb = new StringBuilder("./avroviewer query ");
        sb.append(quoteDoubleShell(file.toAbsolutePath().normalize().toString()));
        if (whereExpression != null && !whereExpression.isBlank()) {
            sb.append(" --where ").append(quoteSingleShell(whereExpression.trim()));
        }
        if (maxResults > 0) {
            sb.append(" --limit ").append(maxResults);
        }
        return sb.toString();
    }

    private static String quoteDoubleShell(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String quoteSingleShell(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private void streamBrowsePage(String actionName, int expectedPageIndex, StreamingPageAction loader) {
        long opId = beginNewOperation(false);
        AtomicBoolean cancelFlag = activeCancelFlag.get();
        long rowOffset = (long) expectedPageIndex * pageNavigator.getPageSize();

        tableViewWindow.prepareForStream(null, rowOffset, "Loading page " + (expectedPageIndex + 1) + "…");
        setStreamingProgress(true, ProgressIndicator.INDETERMINATE_PROGRESS);
        statusLabel.setText("Loading page " + (expectedPageIndex + 1) + "…");
        updateControls();

        FxStreamBatcher batcher = new FxStreamBatcher(
                () -> isCurrentOp(opId),
                chunk -> tableViewWindow.appendRows(chunk)
        );

        ioExecutor.submit(() -> {
            try {
                Page page = loader.load(
                        schema -> Platform.runLater(() -> {
                            if (isCurrentOp(opId)) {
                                tableViewWindow.prepareForStream(schema, rowOffset, "Streaming records…");
                            }
                        }),
                        batcher::enqueue,
                        cancelFlag::get
                );
                batcher.complete(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    updatePageLabel();
                    if (page != null) {
                        statusLabel.setText("Page " + (pageNavigator.getPageIndex() + 1) + " · " + page.records().size() + " rows");
                    }
                    updateControls();
                });
            } catch (Exception ex) {
                batcher.fail(() -> {
                    if (!isCurrentOp(opId)) return;
                    finishOperation();
                    if (!isCancellation(ex)) {
                        reportError("Failed to load " + actionName + " page", ex);
                        statusLabel.setText("Page load failed");
                    }
                    updateControls();
                });
            }
        });
    }

    // ---------------------------
    // Export
    // ---------------------------

    record JsonExportChoice(ExportScope scope, boolean jsonLines) {}

    @FXML
    private void onExportJson() {
        if (jsonExportRunning) {
            return;
        }
        List<Map<String, Object>> rows = tableViewWindow.snapshotVisibleRows();
        if (!fileLoader.isFileOpen() || rows.isEmpty()) {
            statusLabel.setText("Nothing to export");
            return;
        }

        ExportSnapshot snapshot = exportFacade.captureExportSnapshot(rows);
        Dialog<JsonExportChoice> dialog = createJsonExportDialog(snapshot, rows.size());

        Optional<JsonExportChoice> choiceOpt = dialog.showAndWait();
        if (choiceOpt.isEmpty()) return;
        JsonExportChoice choice = choiceOpt.get();

        String ext = choice.jsonLines() ? "jsonl" : "json";
        FileChooser fc = new FileChooser();
        fc.setTitle("Export to " + ext.toUpperCase(Locale.ROOT));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(
                choice.jsonLines() ? "JSON Lines (*.jsonl)" : "JSON (*.json)",
                "*." + ext));
        fc.setInitialFileName("export-" + snapshot.fileNameSuffix(choice.scope()) + "." + ext);
        preferences.getLastDirectory().ifPresent(dir -> fc.setInitialDirectory(dir.toFile()));

        File out = fc.showSaveDialog(table.getScene().getWindow());
        if (out == null) return;
        preferences.setLastDirectory(out.toPath().getParent());

        startJsonExport(out.toPath(), snapshot, choice.scope(), choice.jsonLines(), null);
    }

    Dialog<JsonExportChoice> createJsonExportDialog(ExportSnapshot snapshot, int visibleRowCount) {
        Dialog<JsonExportChoice> dialog = new Dialog<>();
        dialog.setTitle("Export to JSON");
        dialog.setHeaderText("Choose export scope and format");
        if (table.getScene() != null) {
            if (table.getScene().getWindow() != null) {
                dialog.initOwner(table.getScene().getWindow());
            }
            dialog.getDialogPane().getStylesheets().setAll(table.getScene().getStylesheets());
        }

        ToggleGroup scopeGroup = new ToggleGroup();
        RadioButton currentViewRadio = new RadioButton(
                "Current " + snapshot.viewDescription() + " (" + visibleRowCount + " rows)");
        currentViewRadio.setToggleGroup(scopeGroup);
        currentViewRadio.setSelected(true);
        RadioButton allRadio = new RadioButton(
                snapshot.searchMode() ? "All records matching filters" : "All records in file");
        allRadio.setToggleGroup(scopeGroup);

        ToggleGroup formatGroup = new ToggleGroup();
        RadioButton jsonArrayRadio = new RadioButton("JSON Array (.json)");
        jsonArrayRadio.setToggleGroup(formatGroup);
        jsonArrayRadio.setSelected(true);
        RadioButton jsonlRadio = new RadioButton("JSON Lines (.jsonl)");
        jsonlRadio.setToggleGroup(formatGroup);

        Label scopeHeader = new Label("Scope");
        scopeHeader.getStyleClass().add("section-label");
        Label formatHeader = new Label("Format");
        formatHeader.getStyleClass().add("section-label");

        VBox content = new VBox(10,
                scopeHeader,
                currentViewRadio, allRadio,
                new Separator(),
                formatHeader,
                jsonArrayRadio, jsonlRadio
        );
        content.setPadding(new javafx.geometry.Insets(8, 4, 4, 4));
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResultConverter(btn -> btn == ButtonType.OK
                ? new JsonExportChoice(
                        allRadio.isSelected() ? ExportScope.ALL_MATCHING : ExportScope.CURRENT_VIEW,
                        jsonlRadio.isSelected())
                : null);
        return dialog;
    }

    Future<?> startJsonExport(Path outPath,
                              ExportSnapshot snapshot,
                              ExportScope scope,
                              boolean jsonLines,
                              Runnable onComplete) {
        if (jsonExportRunning) {
            return activeJsonExportFuture;
        }
        String scopeDesc = snapshot.scopeDescription(scope);
        jsonExportRunning = true;
        jsonExportCancelled.set(false);
        updateControls();
        if (!operationActive) {
            statusLabel.setText("Exporting " + scopeDesc + " to " + outPath.getFileName() + "…");
        }

        Label exportLabel = new Label("Exporting " + scopeDesc + " to " + outPath.getFileName() + "…");
        ProgressBar exportBar = new ProgressBar(ProgressIndicator.INDETERMINATE_PROGRESS);
        exportBar.setMaxWidth(Double.MAX_VALUE);
        Button cancelExportBtn = new Button("Cancel");
        cancelExportBtn.getStyleClass().add("btn");
        cancelExportBtn.setOnAction(_ -> cancelActiveJsonExport());

        Stage progressStage = createJsonExportProgressStage(exportLabel, exportBar, cancelExportBtn);
        jsonExportProgressStage = progressStage;
        if (progressStage != null) {
            progressStage.show();
        }

        AtomicLong lastUpdate = new AtomicLong(0L);
        AtomicBoolean workerStarted = new AtomicBoolean(false);
        AtomicBoolean finished = new AtomicBoolean(false);
        activeJsonExportCancelCleanup = () -> {
            if (workerStarted.compareAndSet(false, true) && finished.compareAndSet(false, true)) {
                Platform.runLater(() -> {
                    finishJsonExport();
                    if (!operationActive && statusLabel != null) {
                        statusLabel.setText("JSON export cancelled");
                    }
                    if (onComplete != null) onComplete.run();
                });
            }
        };
        Future<?> future = ioExecutor.submit(() -> {
            if (!workerStarted.compareAndSet(false, true)) {
                return;
            }
            try {
                long written = exportFacade.exportToJsonStreaming(
                        outPath,
                        snapshot,
                        scope,
                        jsonLines,
                        (_, current, total) -> {
                            long now = System.currentTimeMillis();
                            if (now - lastUpdate.get() >= 100L || current == total) {
                                lastUpdate.set(now);
                                double prog = total > 0 ? (double) current / total : ProgressIndicator.INDETERMINATE_PROGRESS;
                                Platform.runLater(() -> {
                                    if (!finished.get()) {
                                        exportBar.setProgress(prog);
                                        exportLabel.setText("Exported " + PresentationFormatter.formatCount(current) + " rows…");
                                    }
                                });
                            }
                        }
                );
                if (finished.compareAndSet(false, true)) {
                    Platform.runLater(() -> {
                        finishJsonExport();
                        if (jsonExportCancelled.get()) {
                            if (!operationActive) {
                                statusLabel.setText("JSON export cancelled");
                            }
                        } else if (!operationActive) {
                            statusLabel.setText("Exported " + PresentationFormatter.formatCount(written)
                                    + " rows (" + scopeDesc + ") to " + outPath.getFileName());
                        }
                        if (onComplete != null) onComplete.run();
                    });
                }
            } catch (Exception ex) {
                if (finished.compareAndSet(false, true)) {
                    Platform.runLater(() -> {
                        boolean cancelled = jsonExportCancelled.get() || isCancellation(ex);
                        finishJsonExport();
                        if (cancelled) {
                            if (!operationActive) {
                                statusLabel.setText("JSON export cancelled");
                            }
                        } else {
                            reportError("Export JSON failed", ex);
                            if (!operationActive) {
                                statusLabel.setText("Export JSON failed");
                            }
                        }
                        if (onComplete != null) onComplete.run();
                    });
                }
            }
        });
        activeJsonExportFuture = future;
        return future;
    }

    private Stage createJsonExportProgressStage(Label label, ProgressBar bar, Button cancelBtn) {
        if (table == null || table.getScene() == null || table.getScene().getWindow() == null) {
            return null;
        }
        Stage stage = new Stage();
        stage.setTitle("Exporting JSON");
        stage.initOwner(table.getScene().getWindow());
        stage.initModality(javafx.stage.Modality.NONE);
        stage.setResizable(false);
        HBox btnRow = new HBox(cancelBtn);
        btnRow.setAlignment(javafx.geometry.Pos.CENTER_RIGHT);
        VBox box = new VBox(10, label, bar, btnRow);
        box.setPadding(new javafx.geometry.Insets(14));
        box.setPrefWidth(360);
        box.getStyleClass().add("surface");
        Scene progressScene = new Scene(box);
        if (table.getScene().getStylesheets() != null) {
            progressScene.getStylesheets().setAll(table.getScene().getStylesheets());
        }
        stage.setScene(progressScene);
        stage.setOnCloseRequest(e -> {
            e.consume();
            cancelActiveJsonExport();
        });
        return stage;
    }

    private void finishJsonExport() {
        jsonExportRunning = false;
        activeJsonExportFuture = null;
        activeJsonExportCancelCleanup = null;
        Stage st = jsonExportProgressStage;
        jsonExportProgressStage = null;
        if (st != null && st.isShowing()) {
            st.close();
        }
        updateControls();
    }

    void cancelActiveJsonExport() {
        jsonExportCancelled.set(true);
        Future<?> f = activeJsonExportFuture;
        if (f != null) {
            f.cancel(true);
        }
        Runnable cleanup = activeJsonExportCancelCleanup;
        if (cleanup != null) {
            cleanup.run();
        }
    }

    boolean isJsonExportRunning() {
        return jsonExportRunning;
    }

    @FXML
    private void onExportCsv() {
        List<Map<String, Object>> rows = tableViewWindow.snapshotVisibleRows();
        if (!fileLoader.isFileOpen() || rows.isEmpty()) {
            statusLabel.setText("Nothing to export");
            return;
        }
        ExportSnapshot snapshot = exportFacade.captureExportSnapshot(rows);
        if (exportPreviewDialog == null) {
            exportPreviewDialog = new ExportPreviewDialog(exportFacade, preferences);
        }
        exportPreviewDialog.show(table.getScene(), snapshot);
    }

    // ---------------------------
    // Background Count & Metadata
    // ---------------------------

    private void triggerBackgroundRecordCount(Path targetFile, String fileName, long originOpId) {
        if (targetFile == null) return;
        cancelActiveCount();
        long countId = countSeq.incrementAndGet();

        activeCountFuture = ioExecutor.submit(() -> {
            try {
                AvroFileInfo info = fileLoader.getFileInfo();
                long total = fileLoader.countRecords(targetFile);
                Platform.runLater(() -> {
                    if (countSeq.get() != countId || !Objects.equals(fileLoader.getCurrentFile(), targetFile)) {
                        return;
                    }
                    cachedCodec = info.codec();
                    String displayCodec = (cachedCodec == null || cachedCodec.isBlank() || "null".equalsIgnoreCase(cachedCodec))
                            ? "uncompressed"
                            : cachedCodec;
                    updateFileBadge(fileName, displayCodec + " · " + PresentationFormatter.formatCount(total) + " rows");
                    updatePageLabel();
                    updateControls();
                    refreshFileInfoIfOpen();
                });
            } catch (Exception ignored) {
            }
        });
    }

    private void cancelActiveCount() {
        Future<?> f = activeCountFuture;
        if (f != null) {
            f.cancel(true);
            activeCountFuture = null;
        }
    }

    static long nextScannedOffset(long startRecord, SearchResult result) {
        return result.stopReason() == StopReason.USER_STOPPED
                ? Math.max(startRecord, result.scanned())
                : result.scanned();
    }

    private void resetSearchPagination() {
        lastSearchResultCount = -1;
        lastSearchMatchOffset = 0;
        lastSearchScannedOffset = 0;
        lastSearchRequest = null;
        lastSearchHasMore = false;
    }

    private void refreshFileInfoIfOpen() {
        if (fileInfoWindow.isShowing() && fileLoader.isFileOpen()) {
            Path current = fileLoader.getCurrentFile();
            ioExecutor.submit(() -> {
                try {
                    AvroFileInfo info = fileLoader.getFileInfo();
                    Platform.runLater(() -> {
                        if (fileInfoWindow.isShowing() && Objects.equals(fileLoader.getCurrentFile(), current)) {
                            fileInfoWindow.refresh(info, pageNavigator::totalRecords, () -> fileLoader.countRecords(current));
                        }
                    });
                } catch (Exception ignored) {
                }
            });
        }
    }

    // ---------------------------
    // Operation Fencing & UI Helpers
    // ---------------------------

    private long beginNewOperation(boolean isSearch) {
        activeCancelFlag.get().set(true);
        if (activeSearchControl != null) {
            activeSearchControl.stopRequested().set(true);
        }
        activeCancelFlag.set(new AtomicBoolean(false));
        activeSearchControl = null;
        operationActive = true;
        searchRunning = isSearch;
        return operationSeq.incrementAndGet();
    }

    private void finishOperation() {
        operationActive = false;
        searchRunning = false;
        activeSearchControl = null;
        setSearchButtonRunning(false);
        setStreamingProgress(false, 0);
    }

    private boolean isCurrentOp(long opId) {
        return operationSeq.get() == opId;
    }

    private void setSearchButtonRunning(boolean running) {
        if (applyBtn == null) return;
        if (running) {
            applyBtn.setText("■ Stop");
            applyBtn.getStyleClass().remove("btn-primary");
            if (!applyBtn.getStyleClass().contains("btn-danger")) {
                applyBtn.getStyleClass().add("btn-danger");
            }
        } else {
            applyBtn.setText("Apply");
            applyBtn.getStyleClass().remove("btn-danger");
            if (!applyBtn.getStyleClass().contains("btn-primary")) {
                applyBtn.getStyleClass().add("btn-primary");
            }
        }
    }

    private void setStreamingProgress(boolean visible, double progress) {
        if (searchProgressBar == null) return;
        searchProgressBar.setVisible(visible);
        searchProgressBar.setManaged(visible);
        searchProgressBar.setProgress(progress);
    }

    private void syncPageSizeCombo(int size) {
        if (pageSizeCombo == null) return;
        updatingPageSizeCombo = true;
        try {
            pageSizeCombo.setValue(size);
        } finally {
            updatingPageSizeCombo = false;
        }
    }

    private void updateWindowTitle(String title) {
        if (scene != null && scene.getWindow() instanceof Stage st) {
            st.setTitle(title);
        }
    }

    private void updateFileBadge(String fileName, String meta) {
        if (fileBadgeBox == null) return;
        if (fileName == null || fileName.isBlank()) {
            fileBadgeBox.setVisible(false);
            fileBadgeBox.setManaged(false);
            return;
        }
        fileNameBadge.setText(fileName);
        fileMetaBadge.setText(meta != null ? meta : "");
        fileBadgeBox.setVisible(true);
        fileBadgeBox.setManaged(true);
    }

    /** Releases background threads and secondary windows cleanly on application exit. */
    public void shutdown() {
        beginNewOperation(false);
        cancelActiveCount();
        cancelActiveJsonExport();
        operationActive = false;
        rowViewWindow.closeIfOpen();
        fileInfoWindow.closeIfOpen();
        if (exportPreviewDialog != null) {
            exportPreviewDialog.closeIfOpen();
        }
        Stage st = jsonExportProgressStage;
        jsonExportProgressStage = null;
        if (st != null && st.isShowing()) {
            st.close();
        }
        ioExecutor.shutdownNow();
    }

    private void updateControls() {
        boolean noFile = !fileLoader.isFileOpen();
        boolean busy = operationActive;
        boolean hasRows = table.getItems() != null && !table.getItems().isEmpty();

        if (reloadBtn != null) reloadBtn.setDisable(noFile || busy);
        if (exportJsonBtn != null) exportJsonBtn.setDisable(noFile || !hasRows || busy || jsonExportRunning);
        if (exportCsvBtn != null) exportCsvBtn.setDisable(noFile || !hasRows || busy);
        if (copyCliBtn != null) copyCliBtn.setDisable(noFile);

        if (searchRunning) {
            if (applyBtn != null) applyBtn.setDisable(false);
            if (clearBtn != null) clearBtn.setDisable(true);
            if (pageSizeCombo != null) pageSizeCombo.setDisable(true);
            if (maxResultsField != null) maxResultsField.setDisable(true);
            if (pageInputField != null) pageInputField.setDisable(true);
            if (nextMatchesBtn != null) nextMatchesBtn.setDisable(true);
            prevBtn.setDisable(true);
            nextBtn.setDisable(true);
            return;
        }

        if (applyBtn != null) applyBtn.setDisable(noFile || busy);
        if (clearBtn != null) clearBtn.setDisable(busy);
        if (pageSizeCombo != null) pageSizeCombo.setDisable(noFile || busy);
        if (maxResultsField != null) maxResultsField.setDisable(noFile || busy);

        boolean searchMode = searchFacade.isSearchMode();
        if (nextMatchesBtn != null) {
            boolean showNextMatches = !noFile && searchMode && lastSearchHasMore && lastSearchRequest != null;
            nextMatchesBtn.setVisible(showNextMatches);
            nextMatchesBtn.setManaged(showNextMatches);
            nextMatchesBtn.setDisable(busy);
            if (showNextMatches) {
                nextMatchesBtn.setText("Next " + lastSearchRequest.maxResults() + " ›");
            }
        }
        if (pageInputField != null) {
            pageInputField.setDisable(noFile || busy || searchMode);
        }
        prevBtn.setDisable(noFile || busy || searchMode || pageNavigator.getPageIndex() == 0);

        boolean hasNext = pageNavigator.hasNextPage();
        OptionalInt totalPages = pageNavigator.totalPages();
        if (totalPages.isPresent() && pageNavigator.getPageIndex() + 1 >= totalPages.getAsInt()) {
            hasNext = false;
        }
        nextBtn.setDisable(noFile || busy || searchMode || !hasNext);
    }

    private void updatePageLabel() {
        boolean searchMode = fileLoader.isFileOpen() && searchFacade.isSearchMode();
        if (pageJumpBox != null) {
            pageJumpBox.setVisible(!searchMode);
            pageJumpBox.setManaged(!searchMode);
        }
        if (pageLabel != null) {
            pageLabel.setVisible(searchMode);
            pageLabel.setManaged(searchMode);
        }

        if (!fileLoader.isFileOpen()) {
            if (pageInputField != null) pageInputField.setText("1");
            if (pageTotalLabel != null) {
                pageTotalLabel.setText("");
                pageTotalLabel.setVisible(false);
                pageTotalLabel.setManaged(false);
            }
            if (pageLabel != null) pageLabel.setText("Page 1");
            return;
        }
        if (searchMode) {
            if (pageLabel != null) {
                int count = Math.max(0, lastSearchResultCount);
                if (lastSearchMatchOffset > 0 && count > 0) {
                    pageLabel.setText("Search (" + PresentationFormatter.formatCount(lastSearchMatchOffset + 1)
                            + "–" + PresentationFormatter.formatCount(lastSearchMatchOffset + count) + ")");
                } else {
                    pageLabel.setText("Search (" + PresentationFormatter.formatCount(count) + ")");
                }
            }
            return;
        }
        int current = pageNavigator.getPageIndex() + 1;
        OptionalInt total = pageNavigator.totalPages();
        if (pageInputField != null) {
            pageInputField.setText(String.valueOf(current));
        }
        if (pageTotalLabel != null) {
            if (total.isPresent()) {
                pageTotalLabel.setText("of " + PresentationFormatter.formatCount(total.getAsInt()));
                pageTotalLabel.setVisible(true);
                pageTotalLabel.setManaged(true);
            } else {
                pageTotalLabel.setText("");
                pageTotalLabel.setVisible(false);
                pageTotalLabel.setManaged(false);
            }
        }
        if (pageLabel != null) {
            pageLabel.setText(total.isPresent()
                    ? "Page " + current + " of " + PresentationFormatter.formatCount(total.getAsInt())
                    : "Page " + current);
        }
    }

    private int normalizeMaxResultsField() {
        int defaultMax = searchFacade.getDefaultMaxResults();
        if (maxResultsField == null) {
            maxResultsProperty.set(defaultMax);
            return defaultMax;
        }
        String s = maxResultsField.getText();
        int resolved;
        if (s == null || s.isBlank()) {
            resolved = defaultMax;
        } else {
            try {
                int v = Integer.parseInt(s);
                if (v < 1) {
                    resolved = 1;
                } else if (v > MAX_RESULTS_LIMIT) {
                    resolved = MAX_RESULTS_LIMIT;
                    statusLabel.setText("Max results clamped to " + MAX_RESULTS_LIMIT);
                } else {
                    resolved = v;
                }
            } catch (NumberFormatException ex) {
                resolved = defaultMax;
            }
        }
        maxResultsProperty.set(resolved);
        String desired = String.valueOf(resolved);
        if (!desired.equals(maxResultsField.getText())) {
            maxResultsField.setText(desired);
        }
        return resolved;
    }

    private int safeMaxResults() {
        return normalizeMaxResultsField();
    }

    private void reportError(String title, Throwable ex) {
        errorHandler.accept(title, ex);
    }

    private static boolean isCancellation(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof InterruptedIOException
                    || cur instanceof InterruptedException
                    || cur instanceof java.nio.channels.ClosedByInterruptException
                    || cur instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    @FunctionalInterface
    private interface StreamingPageAction {
        Page load(java.util.function.Consumer<Schema> onSchema,
                  java.util.function.Consumer<List<Map<String, Object>>> onBatch,
                  java.util.function.BooleanSupplier cancelSignal) throws Exception;
    }
}
