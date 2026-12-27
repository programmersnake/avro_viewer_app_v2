package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.VBox;
import org.apache.avro.Schema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configures table columns, progressive streaming appends, bounded single-line cell previews,
 * type-aware sorting, temporal logical-type tooltips, accurate cell column tracking,
 * row-index numbering, and context-menu / keyboard actions.
 */
public class TableViewWindow {

    private static final int CELL_PREVIEW_MAX_CHARS = 300;

    @FunctionalInterface
    public interface CellFilterHandler {
        void onFilterByCell(String fieldName, String value);
    }

    private final TableView<Map<String, Object>> tableView;
    private final RowViewWindow jsonViewer;
    private Schema currentSchema;
    private long rowIndexOffset = 0;
    private String lastInteractedColumn;
    private CellFilterHandler cellFilterHandler;

    public TableViewWindow(TableView<Map<String, Object>> tableView, RowViewWindow jsonViewer) {
        this.tableView = tableView;
        this.jsonViewer = jsonViewer;
        configureRowEvents();
    }

    public void setCellFilterHandler(CellFilterHandler handler) {
        this.cellFilterHandler = handler;
    }

    /**
     * Prepares the table for progressive batch streaming (configures columns if schema changed and clears rows).
     */
    public void prepareForStream(Schema schema, long rowIndexOffset, String placeholderText) {
        this.rowIndexOffset = Math.max(0, rowIndexOffset);
        this.lastInteractedColumn = null;
        if (schema != null && (currentSchema == null || !currentSchema.equals(schema))) {
            configureColumns(schema);
        } else if (schema == null) {
            configureColumns(null);
        }
        tableView.getItems().clear();
        if (placeholderText != null) {
            Label lbl = new Label(placeholderText);
            lbl.getStyleClass().add("muted");
            tableView.setPlaceholder(lbl);
        }
    }

    /**
     * Appends a batch of pre-normalized row maps to the table during progressive streaming.
     */
    public void appendRows(List<Map<String, Object>> batch) {
        if (batch == null || batch.isEmpty()) return;
        tableView.getItems().addAll(batch);
    }

    /**
     * Captures the currently displayed table rows in their active sort order and visible column order.
     */
    public List<Map<String, Object>> snapshotVisibleRows() {
        List<Map<String, Object>> items = tableView.getItems();
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<String> visibleColumns = new ArrayList<>();
        for (TableColumn<Map<String, Object>, ?> col : tableView.getColumns()) {
            if (col.isVisible() && !"#".equals(col.getText())) {
                visibleColumns.add(col.getText());
            }
        }
        List<Map<String, Object>> snapshot = new ArrayList<>(items.size());
        for (Map<String, Object> item : items) {
            if (item == null) continue;
            if (visibleColumns.isEmpty()) {
                snapshot.add(new LinkedHashMap<>(item));
            } else {
                Map<String, Object> ordered = new LinkedHashMap<>(visibleColumns.size());
                for (String colName : visibleColumns) {
                    ordered.put(colName, item.get(colName));
                }
                snapshot.add(ordered);
            }
        }
        return List.copyOf(snapshot);
    }

    public void setPlaceholderText(String title, String subtitle) {
        VBox box = new VBox();
        box.getStyleClass().add("empty-state");
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("empty-state-title");
        box.getChildren().add(titleLabel);
        if (subtitle != null && !subtitle.isBlank()) {
            Label subLabel = new Label(subtitle);
            subLabel.getStyleClass().add("empty-state-subtitle");
            box.getChildren().add(subLabel);
        }
        tableView.setPlaceholder(box);
    }

    /**
     * Formats a raw cell value into a single-line preview capped at {@link #CELL_PREVIEW_MAX_CHARS}
     * without materializing oversized nested collections into huge strings.
     */
    public static String formatCellPreview(Object rawValue) {
        return PresentationFormatter.formatPreview(rawValue, CELL_PREVIEW_MAX_CHARS);
    }

    static int compareCellValues(Object a, Object b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        int rankA = sortRank(a);
        int rankB = sortRank(b);
        if (rankA != rankB) {
            return Integer.compare(rankA, rankB);
        }
        return switch (rankA) {
            case 1 -> Boolean.compare((Boolean) a, (Boolean) b);
            case 2 -> compareNumbers((Number) a, (Number) b);
            default -> formatCellPreview(a).compareTo(formatCellPreview(b));
        };
    }

    private static int sortRank(Object value) {
        if (value instanceof Boolean) return 1;
        if (value instanceof Number) return 2;
        return 3;
    }

    private static int compareNumbers(Number na, Number nb) {
        int classA = numberSortClass(na);
        int classB = numberSortClass(nb);
        if (classA != classB) {
            return Integer.compare(classA, classB);
        }
        if (classA != 0) {
            return 0;
        }
        try {
            return MatchOperation.toBigDecimal(na).compareTo(MatchOperation.toBigDecimal(nb));
        } catch (NumberFormatException ignored) {
            return Double.compare(na.doubleValue(), nb.doubleValue());
        }
    }

    private static int numberSortClass(Number n) {
        if (n instanceof Double d) {
            if (Double.isNaN(d)) return 2;
            if (d == Double.POSITIVE_INFINITY) return 1;
            if (d == Double.NEGATIVE_INFINITY) return -1;
            return 0;
        }
        if (n instanceof Float f) {
            if (Float.isNaN(f)) return 2;
            if (f == Float.POSITIVE_INFINITY) return 1;
            if (f == Float.NEGATIVE_INFINITY) return -1;
            return 0;
        }
        return 0;
    }

    private TableColumn<Map<String, Object>, String> createIndexColumn() {
        TableColumn<Map<String, Object>, String> indexCol = new TableColumn<>("#");
        indexCol.setPrefWidth(52);
        indexCol.setMinWidth(44);
        indexCol.setMaxWidth(80);
        indexCol.setSortable(false);
        indexCol.setReorderable(false);
        indexCol.setCellFactory(_ -> new TableCell<>() {
            {
                getStyleClass().add("row-index-cell");
                setOnMousePressed(_ -> lastInteractedColumn = null);
                setOnContextMenuRequested(_ -> lastInteractedColumn = null);
            }

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || getTableRow() == null || getTableRow().getItem() == null) {
                    setText(null);
                } else {
                    setText(String.valueOf(rowIndexOffset + getIndex() + 1));
                }
            }
        });
        return indexCol;
    }

    private TableColumn<Map<String, Object>, Object> createFieldColumn(Schema.Field field) {
        String fieldName = field.name();
        Schema fieldSchema = field.schema();
        TableColumn<Map<String, Object>, Object> col = new TableColumn<>(fieldName);
        col.setCellValueFactory(cellData -> new SimpleObjectProperty<>(cellData.getValue().get(fieldName)));
        col.setComparator(TableViewWindow::compareCellValues);
        col.setCellFactory(_ -> new TableCell<>() {
            private Tooltip temporalTooltip;

            {
                setOnMousePressed(_ -> lastInteractedColumn = fieldName);
                setOnContextMenuRequested(_ -> lastInteractedColumn = fieldName);
            }

            @Override
            protected void updateItem(Object item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                setText(formatCellPreview(item));
                String hint = PresentationFormatter.formatLogicalTemporal(item, fieldSchema);
                if (hint != null) {
                    if (temporalTooltip == null) {
                        temporalTooltip = new Tooltip();
                    }
                    temporalTooltip.setText(hint);
                    setTooltip(temporalTooltip);
                } else {
                    setTooltip(null);
                }
            }
        });
        col.setPrefWidth(Math.max(120, Math.min(260, fieldName.length() * 11.0 + 24)));
        return col;
    }

    private void configureRowEvents() {
        tableView.getSelectionModel().setCellSelectionEnabled(false);

        tableView.setRowFactory(_ -> {
            TableRow<Map<String, Object>> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    openInspectorForRow(row.getItem());
                }
            });

            ContextMenu menu = new ContextMenu();
            MenuItem inspectItem = new MenuItem("Inspect Record");
            inspectItem.setOnAction(_ -> {
                if (!row.isEmpty()) {
                    openInspectorForRow(row.getItem());
                }
            });

            MenuItem copyCellItem = new MenuItem("Copy Cell Value");
            copyCellItem.setOnAction(_ -> {
                if (!row.isEmpty()) {
                    String colName = focusedColumnName();
                    if (colName != null && !"#".equals(colName)) {
                        Object val = row.getItem().get(colName);
                        copyToClipboard(PresentationFormatter.formatValue(val));
                    }
                }
            });

            MenuItem copyRowJsonItem = new MenuItem("Copy Row as JSON");
            copyRowJsonItem.setOnAction(_ -> {
                if (!row.isEmpty()) {
                    copyToClipboard(JsonSerializer.toJsonSafe(row.getItem()));
                }
            });

            MenuItem filterByCellItem = new MenuItem("Filter by Cell Value");
            filterByCellItem.setOnAction(_ -> {
                if (!row.isEmpty() && cellFilterHandler != null) {
                    String colName = focusedColumnName();
                    if (colName != null && !"#".equals(colName)) {
                        Object val = row.getItem().get(colName);
                        String text = val == null ? null : PresentationFormatter.formatValue(val);
                        cellFilterHandler.onFilterByCell(colName, text);
                    }
                }
            });

            menu.getItems().addAll(inspectItem, new SeparatorMenuItem(), copyCellItem, copyRowJsonItem, new SeparatorMenuItem(), filterByCellItem);
            menu.setOnShowing(_ -> {
                String colName = focusedColumnName();
                boolean hasCol = colName != null && !"#".equals(colName);
                copyCellItem.setDisable(!hasCol);
                filterByCellItem.setDisable(!hasCol || cellFilterHandler == null);
                filterByCellItem.setText(hasCol ? "Filter by " + colName : "Filter by Cell Value");
            });

            row.contextMenuProperty().bind(
                    javafx.beans.binding.Bindings.when(row.emptyProperty())
                            .then((ContextMenu) null)
                            .otherwise(menu)
            );
            return row;
        });

        KeyCodeCombination copyShortcut = new KeyCodeCombination(KeyCode.C, KeyCombination.SHORTCUT_DOWN);
        tableView.setOnKeyPressed(event -> {
            if (event.getCode().isNavigationKey()) {
                lastInteractedColumn = null;
            }
            if (event.getCode() == KeyCode.ENTER) {
                Map<String, Object> recordMap = tableView.getSelectionModel().getSelectedItem();
                if (recordMap != null) {
                    openInspectorForRow(recordMap);
                }
                event.consume();
            } else if (copyShortcut.match(event)) {
                Map<String, Object> recordMap = tableView.getSelectionModel().getSelectedItem();
                if (recordMap != null) {
                    copyToClipboard(JsonSerializer.toJsonSafe(recordMap));
                    event.consume();
                }
            }
        });
    }

    private String focusedColumnName() {
        if (lastInteractedColumn != null && !"#".equals(lastInteractedColumn)) {
            return lastInteractedColumn;
        }
        TablePosition<?, ?> focusedCell = tableView.getFocusModel().getFocusedCell();
        if (focusedCell != null && focusedCell.getTableColumn() != null) {
            return focusedCell.getTableColumn().getText();
        }
        return null;
    }

    private void openInspectorForRow(Map<String, Object> recordMap) {
        String selectedColumn = focusedColumnName();
        if ("#".equals(selectedColumn)) {
            selectedColumn = null;
        }
        jsonViewer.openJsonWindow(recordMap, tableView.getScene(), selectedColumn);
    }

    private static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text != null ? text : "");
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void configureColumns(Schema schema) {
        tableView.getColumns().clear();
        if (schema == null) {
            currentSchema = null;
            return;
        }
        tableView.getColumns().add(createIndexColumn());
        for (Schema.Field field : schema.getFields()) {
            tableView.getColumns().add(createFieldColumn(field));
        }
        currentSchema = schema;
    }
}
