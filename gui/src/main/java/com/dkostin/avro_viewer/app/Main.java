package com.dkostin.avro_viewer.app;

import com.dkostin.avro_viewer.app.cli.CliLaunchDetector;
import com.dkostin.avro_viewer.app.cli.CliMain;
import com.dkostin.avro_viewer.app.ui.Theme;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import com.dkostin.avro_viewer.app.ui.config.AppControllerFactory;
import com.dkostin.avro_viewer.app.ui.config.AppPreferences;
import com.dkostin.avro_viewer.app.ui.main.MainController;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class Main extends Application {

    private MainController controller;

    public static void main(String[] args) {
        if (CliLaunchDetector.isCliInvocation(args)) {
            System.exit(CliMain.execute(args));
            return;
        }
        launch(args);
    }

    @Override
    public void start(Stage stage) throws IOException {
        AppContext ctx = new AppContext(AppPreferences.system());
        AppControllerFactory controllerFactory = new AppControllerFactory(ctx);

        FXMLLoader loader = new FXMLLoader(getClass().getResource("/com/dkostin/avro_viewer/app/ui/main.fxml"));
        loader.setControllerFactory(controllerFactory::create);

        Scene scene = new Scene(loader.load(), 1280, 760);
        Theme initialTheme = ctx.preferences().isDarkTheme() ? Theme.DARK : Theme.LIGHT;
        scene.getStylesheets().setAll(
                getClass().getResource(Theme.BASE.getCssPath()).toExternalForm(),
                getClass().getResource(initialTheme.getCssPath()).toExternalForm()
        );

        controller = loader.getController();
        controller.initTheme(scene);

        stage.setTitle("Avro Viewer");
        stage.setScene(scene);
        stage.show();

        List<String> rawArgs = getParameters().getRaw();
        if (rawArgs != null && rawArgs.size() == 1) {
            Path startupFile = Path.of(rawArgs.getFirst());
            if (Files.isRegularFile(startupFile)) {
                controller.openFilePath(startupFile);
            }
        }
    }

    @Override
    public void stop() {
        if (controller != null) {
            controller.shutdown();
        }
    }
}
