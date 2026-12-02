package com.dkostin.avro_viewer.app.ui.component;

import com.dkostin.avro_viewer.app.config.FilterExpressionFormatter;
import com.dkostin.avro_viewer.app.config.FilterExpressionParser;
import com.dkostin.avro_viewer.app.config.FilterPathValidator;
import com.dkostin.avro_viewer.app.domain.model.fileinfo.SchemaNode;
import com.dkostin.avro_viewer.app.domain.model.filter.*;
import com.dkostin.avro_viewer.app.util.schema.SchemaCatalog;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.apache.avro.Schema;

import java.util.ArrayList;
import java.util.List;

/**
 * UI component for managing dynamic filter groups in either Visual Builder mode
 * (AND within group, OR between groups) or single-line Filter Expression mode.
 */
public class FiltersUi {

    private static class FilterGroupState {
        final List<FilterRowModel> models = new ArrayList<>();
        final List<FilterRowView> views = new ArrayList<>();
    }

    private final VBox filtersContainer;
    private final ObservableList<FilterOption> availableFields = FXCollections.observableArrayList();
    private final List<FilterGroupState> groups = new ArrayList<>();
    private final TextField expressionField = new TextField();
    private final Label expressionErrorLabel = new Label();

    private Schema currentSchema;
    private Runnable onApply;
    private Runnable onFilterChanged;
    private boolean expressionMode = false;
    private boolean suppressExprListener = false;

    public FiltersUi(VBox filtersContainer) {
        this.filtersContainer = filtersContainer;
        initExpressionControls();
        clearFilters();
    }

    private void initExpressionControls() {
        expressionField.setId("filterExpressionField");
        expressionField.getStyleClass().add("code-area");
        expressionField.setPromptText("e.g. (zone = west OR zone = east) AND metric > 10 — Enter to apply");
        HBox.setHgrow(expressionField, Priority.ALWAYS);
        expressionField.setOnAction(_ -> {
            if (onApply != null) {
                onApply.run();
            }
        });
        expressionField.textProperty().addListener((_, _, _) -> {
            if (suppressExprListener) return;
            validateExpressionLive();
            notifyFilterChanged();
        });

        expressionErrorLabel.setId("filterExpressionErrorLabel");
        expressionErrorLabel.getStyleClass().add("error-caption");
        expressionErrorLabel.setWrapText(true);
        expressionErrorLabel.setVisible(false);
        expressionErrorLabel.setManaged(false);
    }

    public boolean isExpressionMode() {
        return expressionMode;
    }

    /**
     * Switches between Builder mode and Expression mode, synchronizing active filters.
     *
     * @return true if the switch succeeded, false if expression syntax prevented switching to Builder.
     */
    public boolean setExpressionMode(boolean targetExpressionMode) {
        if (this.expressionMode == targetExpressionMode) {
            return true;
        }
        if (targetExpressionMode) {
            String formatted = FilterExpressionFormatter.format(collectBuilderGroups());
            setExpressionTextSilently(formatted);
            this.expressionMode = true;
            validateExpressionLive();
            rebuildUI();
            notifyFilterChanged();
            return true;
        } else {
            String raw = expressionField.getText();
            if (raw == null || raw.isBlank()) {
                this.expressionMode = false;
                clearExpressionError();
                resetBuilderGroupsEmpty();
                rebuildUI();
                notifyFilterChanged();
                return true;
            }
            try {
                List<FilterGroup> parsed = FilterExpressionParser.parse(raw);
                this.expressionMode = false;
                clearExpressionError();
                applyGroupsToBuilder(parsed);
                rebuildUI();
                notifyFilterChanged();
                return true;
            } catch (IllegalArgumentException ex) {
                showExpressionError(ex.getMessage());
                return false;
            }
        }
    }

    /**
     * Returns the current filters as a CLI-compatible {@code --where} expression string.
     */
    public String getFilterExpression() {
        if (expressionMode) {
            String raw = expressionField.getText();
            return raw == null ? "" : raw.trim();
        }
        return FilterExpressionFormatter.format(collectBuilderGroups());
    }

    public void setOnApply(Runnable onApply) {
        this.onApply = onApply;
    }

    public void setOnFilterChanged(Runnable onFilterChanged) {
        this.onFilterChanged = onFilterChanged;
    }

    /** Creates a new OR group with one empty filter row and rebuilds the UI. */
    public void addGroup() {
        FilterGroupState group = new FilterGroupState();
        groups.add(group);
        addFilterRow(group);
        rebuildUI();
        notifyFilterChanged();
    }

    /** Resets all filters: one group, one brand-new empty row, and clears expression text. */
    public void clearFilters() {
        setExpressionTextSilently("");
        clearExpressionError();
        resetBuilderGroupsEmpty();
        rebuildUI();
        notifyFilterChanged();
    }

    private void resetBuilderGroupsEmpty() {
        groups.clear();
        FilterGroupState group = new FilterGroupState();
        groups.add(group);
        addFilterRow(group);
    }

    /**
     * Populates the visual filter builder with the given structured groups.
     */
    public void setFilterGroups(List<FilterGroup> newGroups) {
        applyGroupsToBuilder(newGroups);
        if (expressionMode) {
            setExpressionTextSilently(FilterExpressionFormatter.format(collectBuilderGroups()));
            validateExpressionLive();
        }
        rebuildUI();
        notifyFilterChanged();
    }

    private void applyGroupsToBuilder(List<FilterGroup> newGroups) {
        if (newGroups == null || newGroups.isEmpty()) {
            resetBuilderGroupsEmpty();
            return;
        }
        groups.clear();
        for (FilterGroup group : newGroups) {
            if (group == null || group.isEmpty()) continue;
            FilterGroupState state = new FilterGroupState();
            for (FilterCriterion criterion : group.criteria()) {
                addFilterRow(state);
                FilterRowView row = state.views.getLast();
                populateRowView(row, criterion);
            }
            if (!state.views.isEmpty()) {
                groups.add(state);
            }
        }
        if (groups.isEmpty()) {
            resetBuilderGroupsEmpty();
        }
    }

    private void populateRowView(FilterRowView row, FilterCriterion criterion) {
        FilterOption opt = criterion.isWildcard()
                ? FilterOption.ALL_FIELDS
                : resolveOption(criterion.fieldName());
        row.picker().setValue(opt);
        row.model().setField(opt);
        row.opCombo().setValue(criterion.op());
        row.model().setOp(criterion.op());
        if (criterion.op() != MatchOperation.IS_NULL && criterion.op() != MatchOperation.NOT_NULL) {
            String text = criterion.value() == null ? "null" : String.valueOf(criterion.value());
            row.valueField().setText(text);
            row.model().setValue(text);
        }
    }

    /**
     * Updates schema field suggestions AND cleanly resets all active/pending filters
     * so newly opened files always start with a fresh, clean filter state.
     */
    public void resetForSchema(Schema schema) {
        updateAvailableFields(schema);
        clearFilters();
    }

    /**
     * Populates a single filter row directly (used for context-menu "Filter by cell").
     */
    public void setSingleFilter(String path, MatchOperation op, String value) {
        if (path == null || path.isBlank() || op == null) return;
        FilterOption opt = resolveOption(path);
        Object val = (op == MatchOperation.IS_NULL || op == MatchOperation.NOT_NULL)
                ? null
                : (value != null ? value : "");
        setFilterGroups(List.of(new FilterGroup(List.of(new FilterCriterion(opt, op, val)))));
    }

    /** Returns the number of configured filter criteria across all groups (safe during incomplete typing). */
    public int countConfiguredRows() {
        try {
            int total = 0;
            for (FilterGroup group : getFilterGroups()) {
                total += group.criteria().size();
            }
            return total;
        } catch (IllegalArgumentException incompleteExpr) {
            String raw = expressionField.getText();
            return (raw == null || raw.isBlank()) ? 0 : 1;
        }
    }

    public int groupCount() {
        return groups.size();
    }

    /** Collects active filter groups from either Expression mode or Visual Builder mode. */
    public List<FilterGroup> getFilterGroups() {
        if (expressionMode) {
            String raw = expressionField.getText();
            if (raw == null || raw.isBlank()) {
                return List.of();
            }
            try {
                List<FilterGroup> parsed = FilterExpressionParser.parse(raw);
                if (currentSchema != null) {
                    FilterPathValidator.validate(currentSchema, parsed);
                }
                clearExpressionError();
                return parsed;
            } catch (IllegalArgumentException ex) {
                showExpressionError(ex.getMessage());
                throw ex;
            }
        }
        return collectBuilderGroups();
    }

    private List<FilterGroup> collectBuilderGroups() {
        List<FilterGroup> result = new ArrayList<>();
        for (FilterGroupState group : groups) {
            List<FilterCriterion> criteria = collectCriteria(group);
            if (!criteria.isEmpty()) {
                result.add(new FilterGroup(criteria));
            }
        }
        return result;
    }

    private void updateAvailableFields(Schema schema) {
        this.currentSchema = schema;
        List<FilterOption> options = new ArrayList<>();
        options.add(FilterOption.ALL_FIELDS);
        if (schema != null) {
            for (SchemaNode node : SchemaCatalog.paths(schema)) {
                options.add(FilterOption.ofField(node.path(), node.typeDisplay(), node.depth()));
            }
        }
        availableFields.setAll(options);
    }

    private FilterOption resolveOption(String path) {
        String trimmed = path.trim();
        return availableFields.stream()
                .filter(opt -> !opt.wildcard() && opt.fieldName().equalsIgnoreCase(trimmed))
                .findFirst()
                .orElseGet(() -> FilterOption.ofField(trimmed));
    }

    private void addFilterRow(FilterGroupState group) {
        FilterRowModel model = new FilterRowModel();
        group.models.add(model);

        FieldPathPicker picker = new FieldPathPicker(availableFields, () -> currentSchema);
        ComboBox<FilterOption> fieldCombo = picker.getComboBox();
        fieldCombo.setPromptText("Field (or a.b.c path)");

        ComboBox<MatchOperation> opCombo = new ComboBox<>(FXCollections.observableArrayList(MatchOperation.values()));
        opCombo.setPromptText("Condition");
        opCombo.setPrefWidth(145);
        opCombo.setValue(MatchOperation.CONTAINS);

        TextField valueField = new TextField();
        HBox.setHgrow(valueField, Priority.ALWAYS);
        valueField.setPromptText("Value (Enter to apply)");
        valueField.setOnAction(_ -> {
            if (onApply != null) {
                onApply.run();
            }
        });

        Button removeBtn = new Button("✕");
        removeBtn.getStyleClass().addAll("btn", "btn-icon");

        fieldCombo.getEditor().textProperty().addListener((_, _, newVal) -> {
            if (newVal == null || newVal.isBlank()) {
                model.setField(null);
            } else if (newVal.equals("* (All Fields)") || newVal.equals("*")) {
                model.setField(FilterOption.ALL_FIELDS);
            } else {
                model.setField(resolveOption(newVal));
            }
            notifyFilterChanged();
        });
        fieldCombo.valueProperty().addListener((_, _, opt) -> {
            model.setField(opt);
            notifyFilterChanged();
        });

        opCombo.valueProperty().addListener((_, _, newOp) -> {
            model.setOp(newOp);
            boolean noValueNeeded = (newOp == MatchOperation.IS_NULL || newOp == MatchOperation.NOT_NULL);
            valueField.setDisable(noValueNeeded);
            if (noValueNeeded) {
                valueField.clear();
            } else if (newOp == MatchOperation.IN) {
                valueField.setPromptText("e.g. alpha, beta (use \\, for literal comma)");
            } else if (newOp == MatchOperation.SIZE_EQUALS || newOp == MatchOperation.SIZE_GREATER_THAN || newOp == MatchOperation.SIZE_LESS_THAN) {
                valueField.setPromptText("e.g. 1, 5, 10");
            } else {
                valueField.setPromptText("Value (Enter to apply)");
            }
            notifyFilterChanged();
        });
        valueField.textProperty().addListener((_, _, newVal) -> {
            model.setValue(newVal);
            notifyFilterChanged();
        });

        FilterRowView view = new FilterRowView(
                new HBox(8, fieldCombo, opCombo, valueField, removeBtn),
                picker, opCombo, valueField, removeBtn, model
        );
        group.views.add(view);

        removeBtn.setOnAction(_ -> removeFilterRow(group, view));
    }

    private void removeFilterRow(FilterGroupState group, FilterRowView view) {
        group.views.remove(view);
        group.models.remove(view.model());

        if (group.views.isEmpty()) {
            groups.remove(group);
            if (groups.isEmpty()) {
                clearFilters();
                return;
            }
        }
        rebuildUI();
        notifyFilterChanged();
    }

    private void rebuildUI() {
        filtersContainer.getChildren().clear();

        if (expressionMode) {
            HBox exprRow = new HBox(8, expressionField);
            exprRow.setAlignment(Pos.CENTER_LEFT);
            filtersContainer.getChildren().addAll(exprRow, expressionErrorLabel);
            return;
        }

        if (groups.size() == 1) {
            FilterGroupState group = groups.getFirst();
            for (FilterRowView view : group.views) {
                filtersContainer.getChildren().add(view.root());
            }
            Button addBtn = new Button("+ Add filter");
            addBtn.getStyleClass().add("btn-ghost");
            addBtn.setOnAction(_ -> {
                addFilterRow(group);
                rebuildUI();
            });
            filtersContainer.getChildren().add(addBtn);
        } else {
            for (int i = 0; i < groups.size(); i++) {
                if (i > 0) {
                    filtersContainer.getChildren().add(createOrDivider());
                }
                filtersContainer.getChildren().add(buildGroupContainer(groups.get(i)));
            }
        }
    }

    private VBox buildGroupContainer(FilterGroupState group) {
        VBox rowsBox = new VBox(8);
        for (FilterRowView view : group.views) {
            rowsBox.getChildren().add(view.root());
        }

        Button addBtn = new Button("+ Add filter");
        addBtn.getStyleClass().add("btn-ghost");
        addBtn.setOnAction(_ -> {
            addFilterRow(group);
            rebuildUI();
        });

        Button removeGroupBtn = new Button("✕ Remove group");
        removeGroupBtn.getStyleClass().add("btn-danger");
        removeGroupBtn.setOnAction(_ -> {
            groups.remove(group);
            if (groups.isEmpty()) {
                clearFilters();
                return;
            }
            rebuildUI();
            notifyFilterChanged();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox toolbar = new HBox(8, addBtn, spacer, removeGroupBtn);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        VBox container = new VBox(8, rowsBox, toolbar);
        container.getStyleClass().add("filter-group");
        container.setPadding(new Insets(8));
        return container;
    }

    private Label createOrDivider() {
        Label divider = new Label("── OR ──");
        divider.getStyleClass().add("or-divider");
        divider.setMaxWidth(Double.MAX_VALUE);
        divider.setAlignment(Pos.CENTER);
        return divider;
    }

    private List<FilterCriterion> collectCriteria(FilterGroupState group) {
        List<FilterCriterion> criteria = new ArrayList<>();
        for (FilterRowModel model : group.models) {
            FilterOption field = model.getField();
            MatchOperation op = model.getOp();
            String value = model.getValue();
            if (field == null || op == null) continue;

            if ((op == MatchOperation.SIZE_EQUALS || op == MatchOperation.SIZE_GREATER_THAN || op == MatchOperation.SIZE_LESS_THAN) && field.wildcard()) {
                continue;
            }

            if (op == MatchOperation.IS_NULL || op == MatchOperation.NOT_NULL) {
                criteria.add(new FilterCriterion(field, op, null));
            } else if (value != null && !value.isBlank()) {
                String trimmed = value.trim();
                Object parsedValue = trimmed.equalsIgnoreCase("null") ? null : trimmed;
                criteria.add(new FilterCriterion(field, op, parsedValue));
            }
        }
        return criteria;
    }

    public void addFilterFor(String path) {
        if (path == null || path.isBlank()) return;
        if (expressionMode) {
            String addition = path.trim() + " = ";
            String current = expressionField.getText() == null ? "" : expressionField.getText().trim();
            expressionField.setText(current.isEmpty() ? addition : current + " AND " + addition);
            expressionField.requestFocus();
            expressionField.positionCaret(expressionField.getText().length());
            return;
        }
        FilterOption targetOption = resolveOption(path);

        for (FilterGroupState group : groups) {
            for (FilterRowView view : group.views) {
                if (view.model().getField() == null) {
                    view.picker().setValue(targetOption);
                    view.model().setField(targetOption);
                    notifyFilterChanged();
                    return;
                }
            }
        }

        if (groups.isEmpty()) {
            addGroup();
        }
        FilterGroupState lastGroup = groups.getLast();
        addFilterRow(lastGroup);
        FilterRowView lastView = lastGroup.views.getLast();
        lastView.picker().setValue(targetOption);
        lastView.model().setField(targetOption);
        rebuildUI();
        notifyFilterChanged();
    }

    /**
     * Updates field options for the schema without clearing existing rows.
     */
    public void updateFieldOptions(Schema schema) {
        updateAvailableFields(schema);
        for (FilterGroupState group : groups) {
            for (FilterRowView view : group.views) {
                view.picker().validateCurrentText();
            }
        }
        if (expressionMode) {
            validateExpressionLive();
        }
    }

    private void setExpressionTextSilently(String text) {
        suppressExprListener = true;
        try {
            expressionField.setText(text != null ? text : "");
        } finally {
            suppressExprListener = false;
        }
    }

    private void validateExpressionLive() {
        if (!expressionMode) return;
        String raw = expressionField.getText();
        if (raw == null || raw.isBlank()) {
            clearExpressionError();
            return;
        }
        try {
            List<FilterGroup> parsed = FilterExpressionParser.parse(raw);
            if (currentSchema != null) {
                FilterPathValidator.validate(currentSchema, parsed);
            }
            clearExpressionError();
        } catch (IllegalArgumentException ex) {
            showExpressionError(ex.getMessage());
        }
    }

    private void showExpressionError(String message) {
        if (!expressionField.getStyleClass().contains("field-invalid")) {
            expressionField.getStyleClass().add("field-invalid");
        }
        expressionErrorLabel.setText(message != null ? message : "Invalid filter expression");
        expressionErrorLabel.setVisible(true);
        expressionErrorLabel.setManaged(true);
    }

    private void clearExpressionError() {
        expressionField.getStyleClass().remove("field-invalid");
        expressionErrorLabel.setText("");
        expressionErrorLabel.setVisible(false);
        expressionErrorLabel.setManaged(false);
    }

    private void notifyFilterChanged() {
        if (onFilterChanged != null) {
            onFilterChanged.run();
        }
    }

    public record FilterRowView(
            HBox root,
            FieldPathPicker picker,
            ComboBox<MatchOperation> opCombo,
            TextField valueField,
            Button removeBtn,
            FilterRowModel model
    ) {
        public ComboBox<FilterOption> fieldCombo() {
            return picker.getComboBox();
        }
    }
}
