package com.dkostin.avro_viewer.app.ui.component;

import javafx.scene.control.Alert;
import javafx.stage.Window;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;

@Slf4j
public final class ErrorAlert {

    private ErrorAlert() {}

    public static void showError(String title, Throwable ex) {
        Window owner = Window.getWindows().stream()
                .filter(Window::isFocused)
                .findFirst()
                .orElseGet(() -> Window.getWindows().stream().filter(Window::isShowing).findFirst().orElse(null));
        Collection<String> stylesheets = owner != null && owner.getScene() != null
                ? owner.getScene().getStylesheets()
                : List.of();
        showError(owner, stylesheets, title, ex);
    }

    public static void showError(Window owner, Collection<String> stylesheets, String title, Throwable ex) {
        String message = ex != null && ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : (ex != null ? ex.toString() : "Unexpected error");
        log.error("{}: {}", title, message, ex);

        Alert alert = new Alert(Alert.AlertType.ERROR);
        if (owner != null) {
            alert.initOwner(owner);
        }
        if (stylesheets != null && !stylesheets.isEmpty()) {
            alert.getDialogPane().getStylesheets().setAll(stylesheets);
        }
        alert.setTitle(title);
        alert.setHeaderText(ex != null ? ex.getClass().getSimpleName() : "Error");
        alert.setContentText(message);
        alert.showAndWait();
    }
}
