module com.dkostin.avro_viewer.app.core {
    requires static lombok;
    requires transitive org.apache.avro;
    requires transitive tools.jackson.databind;
    requires tools.jackson.dataformat.csv;
    requires org.slf4j;

    exports com.dkostin.avro_viewer.app.config;
    exports com.dkostin.avro_viewer.app.domain.model;
    exports com.dkostin.avro_viewer.app.domain.model.fileinfo;
    exports com.dkostin.avro_viewer.app.domain.model.filter;
    exports com.dkostin.avro_viewer.app.domain.state;
    exports com.dkostin.avro_viewer.app.service.api;
    exports com.dkostin.avro_viewer.app.service.impl;
    exports com.dkostin.avro_viewer.app.util;
    exports com.dkostin.avro_viewer.app.util.schema;
}
