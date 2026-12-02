module com.dkostin.avro_viewer.app {
    requires com.dkostin.avro_viewer.app.core;
    requires com.dkostin.avro_viewer.app.cli;
    requires javafx.controls;
    requires javafx.fxml;
    requires javafx.graphics;
    requires static lombok;
    requires org.slf4j;
    requires java.naming;
    requires java.prefs;

    opens com.dkostin.avro_viewer.app.ui to javafx.fxml;
    opens com.dkostin.avro_viewer.app.ui.config to javafx.fxml;
    opens com.dkostin.avro_viewer.app.ui.component to javafx.fxml;
    opens com.dkostin.avro_viewer.app.ui.main to javafx.fxml;

    exports com.dkostin.avro_viewer.app;
}
