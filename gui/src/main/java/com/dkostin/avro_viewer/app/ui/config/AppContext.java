package com.dkostin.avro_viewer.app.ui.config;

import com.dkostin.avro_viewer.app.config.FilterPredicateFactory;

import com.dkostin.avro_viewer.app.service.api.ExportFacade;
import com.dkostin.avro_viewer.app.service.api.FileLoader;
import com.dkostin.avro_viewer.app.service.api.PageNavigator;
import com.dkostin.avro_viewer.app.service.api.SearchFacade;
import com.dkostin.avro_viewer.app.service.impl.AvroFileServiceImpl;
import com.dkostin.avro_viewer.app.service.impl.ExportServiceImpl;
import com.dkostin.avro_viewer.app.service.impl.ViewerServiceImpl;
import com.dkostin.avro_viewer.app.ui.component.RowViewWindow;

import java.util.Objects;

public final class AppContext {

    private final RowViewWindow rowViewWindow;
    private final ViewerServiceImpl viewerService;
    private final AppPreferences preferences;

    public AppContext() {
        this(AppPreferences.inMemory());
    }

    public AppContext(AppPreferences preferences) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
        this.rowViewWindow = new RowViewWindow();

        var filterPredicateFactory = new FilterPredicateFactory();
        var avroFileService = new AvroFileServiceImpl(filterPredicateFactory);
        var exportService = new ExportServiceImpl();

        this.viewerService = new ViewerServiceImpl(avroFileService, exportService, filterPredicateFactory);
        this.viewerService.setPageSize(this.preferences.getPageSize());
    }

    public AppPreferences preferences() {
        return preferences;
    }

    public RowViewWindow jsonWindow() {
        return rowViewWindow;
    }

    public FileLoader fileLoader() {
        return viewerService;
    }

    public PageNavigator pageNavigator() {
        return viewerService;
    }

    public SearchFacade searchFacade() {
        return viewerService;
    }

    public ExportFacade exportFacade() {
        return viewerService;
    }
}
