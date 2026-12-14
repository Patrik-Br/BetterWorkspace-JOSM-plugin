package org.openstreetmap.josm.plugins.betterworkspace;

import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.validation.OsmValidator;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MainMenu;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.DialogsPanel;
import org.openstreetmap.josm.plugins.Plugin;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.betterworkspace.validation.BuildingOverlappingResidentialArea;
import org.openstreetmap.josm.plugins.betterworkspace.validation.HamletVillageTaggingMismatch;
import org.openstreetmap.josm.plugins.betterworkspace.validation.HighwayClassificationMismatch;
import org.openstreetmap.josm.plugins.betterworkspace.validation.OverlappingLanduseAreas;
import org.openstreetmap.josm.plugins.betterworkspace.validation.PlaceNodeOutsideResidential;
import org.openstreetmap.josm.plugins.betterworkspace.validation.ResidentialMultiplePlaceNodes;
import org.openstreetmap.josm.plugins.betterworkspace.validation.ResidentialWithoutHighway;
import org.openstreetmap.josm.plugins.betterworkspace.validation.ResidentialWithoutPlaceNode;
import org.openstreetmap.josm.plugins.panelorder.ArrangePanelsDialog;
import org.openstreetmap.josm.plugins.panelorder.PanelReorderer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * Entry point. Builds the "BetterWorkspace" menu in JOSM's menu bar, right after "More tools".
 */
public class BetterWorkspacePlugin extends Plugin {

    /** Plugin-Version from MANIFEST.MF, as read by JOSM - see {@link #userAgent()}. */
    private static String version;

    private final JMenuItem arrangePanelsItem;

    public BetterWorkspacePlugin(PluginInformation info) {
        super(info);
        version = info.version;

        // First, so the decoder is in place before JOSM restores any .webp imagery layers.
        safely("WebP imagery support", WebPSupport::install);

        safely("residential-multiple-place-nodes validator", () -> OsmValidator.addTest(ResidentialMultiplePlaceNodes.class));
        safely("hamlet/village tagging mismatch validator", () -> OsmValidator.addTest(HamletVillageTaggingMismatch.class));
        safely("residential without place node validator", () -> OsmValidator.addTest(ResidentialWithoutPlaceNode.class));
        safely("place node outside residential validator", () -> OsmValidator.addTest(PlaceNodeOutsideResidential.class));
        safely("highway classification mismatch validator", () -> OsmValidator.addTest(HighwayClassificationMismatch.class));
        safely("residential without highway validator", () -> OsmValidator.addTest(ResidentialWithoutHighway.class));
        safely("overlapping landuse areas validator", () -> OsmValidator.addTest(OverlappingLanduseAreas.class));
        safely("building overlaps residential landuse validator", () -> OsmValidator.addTest(BuildingOverlappingResidentialArea.class));

        // Primes the preference so it shows up in Preferences -> Advanced Preferences right
        // away, rather than only appearing the first time TodoBehaviorSync actually reads it.
        safely("todo-keep-done preference priming", () -> Config.getPref().getBoolean(TodoBehaviorSync.PREF_KEEP_DONE, true));
        safely("tm-imagery-offset preference priming",
                () -> Config.getPref().getBoolean(TmImageryOffsetSync.PREF_ENABLED, true));
        // MainApplication.getLayerManager() is available immediately (unlike the mapFrameInitialized
        // hooks below, which need a MapFrame) - no need to wait/retry.
        safely("tm imagery offset sync", TmImageryOffsetSync::install);

        // No icon on the title: JOSM's own menu-bar entries have none (the items inside keep theirs).
        // Grouped by how often they're used, most used first.
        JMenu bwMenu = new JMenu(I18n.tr("BetterWorkspace"));
        safely("Load task grid menu item", () -> bwMenu.add(new LoadTmTaskGridAction()));
        safely("Secondary map view menu item", () -> bwMenu.add(new SecondaryMapViewAction()));
        safely("Batch download menu item", () -> bwMenu.add(new BatchDownloadAction()));
        safely("Load Esri imagery dates menu item", () -> bwMenu.add(new LoadEsriImageryDatesAction()));
        safely("Quick TMS menu item", () -> bwMenu.add(new QuickTmsAction()));
        bwMenu.addSeparator();
        safely("Find HOT TM projects menu item", () -> bwMenu.add(new FindTmProjectsAction()));
        safely("Split area menu item", () -> bwMenu.add(new SplitAreaAction()));
        safely("Save areas as GeoJSON menu item", () -> bwMenu.add(new SaveAreasGeoJsonAction()));
        bwMenu.addSeparator();
        safely("Manage validation rules menu item", () -> bwMenu.add(new ManageValidationRulesAction()));
        safely("Set TM API token menu item", () -> bwMenu.add(new SetTmApiTokenAction()));

        JMenuItem arrangePanelsMenuItem = null;
        try {
            arrangePanelsMenuItem = bwMenu.add(new ArrangePanelsAction());
        } catch (RuntimeException | LinkageError e) {
            Logging.warn("BetterWorkspace: Arrange side panels menu item failed to initialize");
            Logging.warn(e);
        }
        arrangePanelsItem = arrangePanelsMenuItem;

        safely("Toggle active layer menu item", () -> bwMenu.add(new ToggleActiveLayerAction()));
        safely("Multi validation prep menu item", () -> bwMenu.add(new MultiValidationPrepAction()));

        // Its own entry in the menu bar, right after "More tools" (earlier versions had it as a
        // submenu of More tools). Deferred via invokeLater so it's added after every plugin's own
        // constructor-time menu setup has run. addMenu registers the mnemonic as the JOSM shortcut
        // "Menu: BetterWorkspace" (Alt+B - no JOSM core menu uses B), changeable in Preferences.
        SwingUtilities.invokeLater(() -> safely("adding the BetterWorkspace menu to the menu bar", () -> {
            MainMenu menuBar = MainApplication.getMenu();
            int moreTools = menuBar.getComponentIndex(menuBar.moreToolsMenu);
            int position = moreTools >= 0 ? moreTools + 1 : menuBar.getDefaultMenuPos();
            menuBar.addMenu(bwMenu, "BetterWorkspace", KeyEvent.VK_B,
                    Math.min(position, menuBar.getComponentCount()), null);
            // JOSM core creates More tools hidden and shows it when a plugin adds an item through
            // MainMenu.add. BetterWorkspace used to show it unconditionally - keep it visible if
            // another plugin put items there directly, so they don't disappear with this change.
            if (menuBar.moreToolsMenu.getMenuComponentCount() > 0) {
                menuBar.moreToolsMenu.setVisible(true);
            }
        }));
    }

    @Override
    public void mapFrameInitialized(MapFrame oldFrame, MapFrame newFrame) {
        if (arrangePanelsItem != null) {
            arrangePanelsItem.setEnabled(newFrame != null);
        }
        if (newFrame != null) {
            safely("saved panel order", () -> applySavedOrderWhenReady(newFrame, 20));
            safely("author-select hook", () -> AuthorSelectHook.installWhenReady(newFrame, 20));
            // up to 30s - this user's JOSM loads 70+ plugins
            safely("todo behavior sync", () -> TodoBehaviorSync.installWhenReady(newFrame, 120));
            safely("create-filter-from-tag menu hook", () -> CreateFilterFromTagAction.install(newFrame));
            safely("status bar area field", () -> StatusBarArea.install(newFrame));
        } else {
            safely("secondary map view close", SecondaryMapViewAction::closeIfOpen);
            safely("status bar area field removal", StatusBarArea::uninstall);
        }
    }

    /** User-Agent for this plugin's own HTTP requests, e.g. {@code BetterWorkspace-JOSMPlugin/1.3.6}. */
    static String userAgent() {
        String v = version;
        return v == null || v.isEmpty() ? "BetterWorkspace-JOSMPlugin" : "BetterWorkspace-JOSMPlugin/" + v;
    }

    // Isolates one startup step so a bug or a JOSM-core API change in it is logged and skipped
    // instead of aborting the rest of BetterWorkspace's setup.
    private static void safely(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | LinkageError e) {
            Logging.warn("BetterWorkspace: " + what + " failed to initialize");
            Logging.warn(e);
        }
    }

    private void applySavedOrderWhenReady(MapFrame mapFrame, int retriesLeft) {
        Timer timer = new Timer(250, null);
        timer.addActionListener(e -> {
            timer.stop();
            if (MainApplication.getMap() != mapFrame) {
                return;
            }
            DialogsPanel dialogsPanel = PanelReorderer.findDialogsPanel((Container) mapFrame);
            if (dialogsPanel != null && dialogsPanel.initialized) {
                PanelReorderer.applySavedOrder(mapFrame);
                Logging.debug("BetterWorkspace: saved panel order applied");
            } else if (retriesLeft > 0) {
                applySavedOrderWhenReady(mapFrame, retriesLeft - 1);
            } else {
                Logging.warn("BetterWorkspace: dialogs panel never became ready, giving up");
            }
        });
        timer.setRepeats(false);
        timer.start();
    }

    private static final class ArrangePanelsAction extends JosmAction {
        ArrangePanelsAction() {
            super(I18n.tr("Arrange side panels..."), "betterworkspace/arrange-panels",
                    I18n.tr("Change the top-to-bottom order of the panels docked on the right side (BetterWorkspace)"),
                    Shortcut.registerShortcut("betterworkspace:arrangepanels",
                            I18n.tr("Arrange side panels... - BetterWorkspace"), KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                    true, "betterworkspace:arrangepanels", false);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            MapFrame mapFrame = MainApplication.getMap();
            if (mapFrame == null) {
                return;
            }
            new ArrangePanelsDialog(mapFrame).showAndApply(mapFrame);
        }
    }
}
