package com.dkostin.avro_viewer.app;

import com.dkostin.avro_viewer.app.cli.CliLaunchDetector;
import com.dkostin.avro_viewer.app.ui.config.AppContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GuiConfigAndCliBridgeTest {

    @Test
    void detectsCliCommandsAndFlagsWithoutStartingGui() {
        for (String cmd : new String[]{"guide", "info", "schema", "query", "sample", "stats", "distinct", "diff",
                "--cli", "--help", "-h", "--version", "-V", "--ai-help"}) {
            assertTrue(CliLaunchDetector.isCliInvocation(new String[]{cmd}), "Expected CLI mode for: " + cmd);
        }

        assertArrayEquals(new String[]{"info", "data.avro"},
                CliLaunchDetector.normalizeArgs(new String[]{"--cli", "info", "data.avro"}));
        assertArrayEquals(new String[]{"guide"},
                CliLaunchDetector.normalizeArgs(new String[]{"--ai-help"}));
    }

    @Test
    void routesEmptyArgsAndAvroFilePathToGuiMode() {
        assertFalse(CliLaunchDetector.isCliInvocation(new String[0]));
        assertFalse(CliLaunchDetector.isCliInvocation(null));
        assertFalse(CliLaunchDetector.isCliInvocation(new String[]{"/tmp/dataset.avro"}));
    }

    @Test
    void appContextWiresAllServiceFacades() {
        AppContext ctx = new AppContext();
        assertNotNull(ctx.fileLoader());
        assertNotNull(ctx.pageNavigator());
        assertNotNull(ctx.searchFacade());
        assertNotNull(ctx.exportFacade());
        assertNotNull(ctx.jsonWindow());
    }
}
