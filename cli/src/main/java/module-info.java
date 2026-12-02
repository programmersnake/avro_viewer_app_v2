module com.dkostin.avro_viewer.app.cli {
    requires transitive com.dkostin.avro_viewer.app.core;
    requires ch.qos.logback.classic;
    requires ch.qos.logback.core;
    requires org.slf4j;

    exports com.dkostin.avro_viewer.app.cli;
}
