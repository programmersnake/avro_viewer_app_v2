package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.util.AvroNormalizer;
import com.dkostin.avro_viewer.app.util.JsonSerializer;
import com.dkostin.avro_viewer.app.util.PresentationFormatter;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configures table columns, progressive streaming appends, single-line cell previews,
 * row-index numbering, and context-menu actions.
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

    public void updateTableData(List<GenericRecord> records, Schema schema) {
        if (currentSchema == null || !currentSchema.equals(schema)) {
            configureColumns(schema);
        }
        ObservableList<Map<String, Object>> items = recordsToItems(records);
        tableView.setItems(items);
    }

    public void updateSearchData(List<Map<String, Object>> normalizedRecords, Schema schema) {
        this.rowIndexOffset = 0;
        if (currentSchema == null || !currentSchema.equals(schema)) {
            configureColumns(schema);
        }
        tableView.setItems(FXCollections.observableArrayList(normalizedRecords));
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
        javafx.scene.layout.VBox box = new javafx.scene.layout.VBox();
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
     * so wide or multi-line values do not blow up JavaFX TableView row height or text layout.
     */
    public static String formatCellPreview(Object rawValue) {
        String formatted = PresentationFormatter.formatValue(rawValue);
        if (formatted.isEmpty()) {
            return "";
        }
        String singleLine = formatted
                .replace("\r\n", " ↵ ")
                .replace("\n", " ↵ ")
                .replace("\r", " ↵ ");
        if (singleLine.length() > CELL_PREVIEW_MAX_CHARS) {
            return singleLine.substring(0, CELL_PREVIEW_MAX_CHARS - 1) + "…";
        }
        return singleLine;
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

    private static TableColumn<Map<String, Object>, String> getMapStringTableColumn(String fieldName) {
        TableColumn<Map<String, Object>, String> col = new TableColumn<>(fieldName);
        col.setCellValueFactory(cellData -> new ReadOnlyStringWrapper(
                formatCellPreview(cellData.getValue().get(fieldName))
        ));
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

        tableView.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                Map<String, Object> recordMap = tableView.getSelectionModel().getSelectedItem();
                if (recordMap != null) {
                    openInspectorForRow(recordMap);
                }
                event.consume();
            }
        });
    }

    private String focusedColumnName() {
        TablePosition<Map<String, Object>, ?> focusedCell = tableView.getFocusModel().getFocusedCell();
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
            tableView.getColumns().add(getMapStringTableColumn(field.name()));
        }
        currentSchema = schema;
    }

    private ObservableList<Map<String, Object>> recordsToItems(List<GenericRecord> records) {
        ObservableList<Map<String, Object>> items = FXCollections.observableArrayList();
        if (currentSchema == null) return items;
        for (GenericRecord record : records) {
            items.add(recordToMap(record));
        }
        return items;
    }

    private Map<String, Object> recordToMap(GenericRecord record) {
        Map<String, Object> rowMap = new LinkedHashMap<>();
        for (Schema.Field field : currentSchema.getFields()) {
            rowMap.put(field.name(), AvroNormalizer.normalize(record.get(field.name()), field.schema()));
        }
        return rowMap;
    }
}
