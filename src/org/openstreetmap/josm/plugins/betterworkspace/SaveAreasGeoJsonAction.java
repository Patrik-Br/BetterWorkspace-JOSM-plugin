package org.openstreetmap.josm.plugins.betterworkspace;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * "Save areas as separate GeoJSON files": writes each selected area (closed way or multipolygon) - or,
 * with nothing selected, every area in the layer - to its own GeoJSON file, named after the area and
 * saved as a polygon whatever the map style. Made for the parts of {@link SplitAreaAction}, but works
 * for any areas. The files are built by {@link GeoJsonAreaExport}, and written in the background with a
 * progress bar and Cancel, so saving thousands of areas doesn't freeze JOSM.
 */
final class SaveAreasGeoJsonAction extends JosmAction {

    /** JOSM's own preference for the folder its file dialogs open in. */
    private static final String PREF_LAST_DIRECTORY = "lastDirectory";
    /** How many existing file names the "replace them?" question lists. */
    private static final int LIST_EXISTING = 5;
    /** The progress dialog only appears if saving takes longer than this (ms) - a few files take a fraction of it. */
    private static final int PROGRESS_DELAY_MS = 400;

    SaveAreasGeoJsonAction() {
        super(I18n.tr("Save areas as separate GeoJSON files..."), "betterworkspace/save-areas-geojson",
                I18n.tr("Save each selected area - or every area in the layer - as its own GeoJSON polygon file, "
                        + "named after the area (BetterWorkspace)"),
                Shortcut.registerShortcut("betterworkspace:saveareasgeojson",
                        I18n.tr("Save areas as separate GeoJSON files - BetterWorkspace"), KeyEvent.CHAR_UNDEFINED,
                        Shortcut.NONE),
                true, "betterworkspace:saveareasgeojson", false);
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = MainApplication.getLayerManager().getActiveDataSet();
        if (ds == null) {
            warn(I18n.tr("Open the layer with the areas to save first."));
            return;
        }
        List<OsmPrimitive> areas = areasToSave(ds);
        if (areas == null) {
            return;
        }
        try {
            for (OsmPrimitive area : areas) {
                if (area instanceof Relation r) {
                    AreaSelection.checkComplete(r);
                }
            }
        } catch (IllegalStateException ex) {
            warn(ex.getMessage());
            return;
        }
        List<String> fileNames = GeoJsonAreaExport.fileNames(areas);
        Path folder = chooseFolder(fileNames);
        if (folder != null) {
            startSaving(ds, areas, fileNames, folder);
        }
    }

    /**
     * The selected areas or, with nothing selected and after asking, every area in the layer - sorted
     * by name, so unnamed and same-named areas are numbered in a stable order. Null if there's nothing
     * to save or the user said no.
     */
    private static List<OsmPrimitive> areasToSave(DataSet ds) {
        if (!ds.getSelected().isEmpty()) {
            List<OsmPrimitive> areas = new ArrayList<>(AreaSelection.areasIn(ds.getSelected()));
            if (areas.isEmpty()) {
                warn(I18n.tr("None of the selected objects is an area. Select closed ways or multipolygons - "
                        + "or select nothing to save every area in the layer."));
                return null;
            }
            sortByName(areas);
            return areas;
        }
        List<OsmPrimitive> all = new ArrayList<>();
        all.addAll(ds.getWays());
        all.addAll(ds.getRelations());
        all.removeIf(OsmPrimitive::isDeleted);
        List<OsmPrimitive> areas = new ArrayList<>(AreaSelection.areasIn(all));
        if (areas.isEmpty()) {
            warn(I18n.tr("This layer has no areas to save - no closed ways or multipolygons."));
            return null;
        }
        sortByName(areas);
        int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
                I18n.trn("Nothing is selected. Save the {0} area in this layer as a GeoJSON file?",
                        "Nothing is selected. Save all {0} areas in this layer, one GeoJSON file each?",
                        areas.size(), areas.size()),
                "BetterWorkspace", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        return answer == JOptionPane.OK_OPTION ? areas : null;
    }

    /**
     * Sorts by name (case ignored, unnamed last), then by id - so the {@code area_N} numbers and
     * {@code _2} suffixes of {@link GeoJsonAreaExport#fileNames} don't depend on the order the areas
     * were selected in.
     */
    static void sortByName(List<OsmPrimitive> areas) {
        areas.sort(Comparator
                .comparing((OsmPrimitive p) -> AreaSelection.nameOf(p), Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparingLong(p -> Math.abs(p.getUniqueId())));
    }

    /** Asks for the folder - and, if some of the files are already in it, whether to replace them. Null if cancelled. */
    private static Path chooseFolder(List<String> fileNames) {
        JFileChooser chooser = new JFileChooser(Config.getPref().get(PREF_LAST_DIRECTORY, null));
        chooser.setDialogTitle(I18n.trn("Choose a folder for the GeoJSON file",
                "Choose a folder for the {0} GeoJSON files", fileNames.size(), fileNames.size()));
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);
        while (chooser.showDialog(MainApplication.getMainFrame(), I18n.tr("Save here")) == JFileChooser.APPROVE_OPTION) {
            File chosen = chooser.getSelectedFile() != null ? chooser.getSelectedFile() : chooser.getCurrentDirectory();
            if (chosen == null || !chosen.isDirectory()) {
                warn(I18n.tr("Choose an existing folder."));
                continue;
            }
            Path folder = chosen.toPath();
            List<String> existing = GeoJsonAreaExport.existing(folder, fileNames);
            if (!existing.isEmpty() && !confirmReplace(existing)) {
                continue;
            }
            Config.getPref().put(PREF_LAST_DIRECTORY, folder.toString());
            return folder;
        }
        return null;
    }

    private static boolean confirmReplace(List<String> existing) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < Math.min(LIST_EXISTING, existing.size()); i++) {
            names.append("\n  ").append(existing.get(i));
        }
        if (existing.size() > LIST_EXISTING) {
            names.append("\n  ").append(I18n.tr("... and {0} more", existing.size() - LIST_EXISTING));
        }
        return JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
                I18n.trn("{0} file already exists in this folder:", "{0} files already exist in this folder:",
                        existing.size(), existing.size()) + names + "\n\n"
                        + I18n.trn("Replace it?", "Replace them?", existing.size()),
                "BetterWorkspace", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION;
    }

    // =====================================================================
    //  Saving (in the background, with progress and Cancel)
    // =====================================================================

    /**
     * What the background save hands to the UI thread: how many files were written, how many areas had
     * no usable outline, and the file that couldn't be written (with why), if any.
     */
    private record Saved(int written, int skipped, String failedFile, IOException error) {
    }

    private static void startSaving(DataSet ds, List<OsmPrimitive> areas, List<String> fileNames, Path folder) {
        int total = areas.size();
        AtomicBoolean cancelled = new AtomicBoolean();
        JDialog[] holder = new JDialog[1];
        JDialog progress = ProgressDialog.build(I18n.trn("Saving {0} GeoJSON file...", "Saving {0} GeoJSON files...",
                total, total), () -> {
                    cancelled.set(true);
                    holder[0].dispose();
                });
        holder[0] = progress;
        Timer showLater = new Timer(PROGRESS_DELAY_MS, ev -> {
            if (!cancelled.get()) {
                progress.setVisible(true);
            }
        });
        showLater.setRepeats(false);

        SwingWorker<Saved, Void> worker = new SwingWorker<>() {
            @Override
            protected Saved doInBackground() {
                int written = 0;
                int skipped = 0;
                for (int i = 0; i < total && !cancelled.get(); i++) {
                    // Read the area under the layer's read lock, as JOSM asks of code outside the UI
                    // thread - only while building this one file, so JOSM stays usable meanwhile.
                    String json;
                    Lock lock = ds.getReadLock();
                    lock.lock();
                    try {
                        json = GeoJsonAreaExport.json(areas.get(i));
                    } finally {
                        lock.unlock();
                    }
                    if (json == null) {
                        skipped++;
                    } else {
                        try {
                            GeoJsonAreaExport.write(folder, fileNames.get(i), json);
                            written++;
                        } catch (IOException ex) {
                            return new Saved(written, skipped, fileNames.get(i), ex);
                        }
                    }
                    int done = i + 1;
                    SwingUtilities.invokeLater(() -> showProgress(progress, done, total));
                }
                return new Saved(written, skipped, null, null);
            }

            @Override
            protected void done() {
                showLater.stop();
                progress.dispose();
                try {
                    showResult(get(), total, folder, cancelled.get());
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    Logging.warn(cause);
                    JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                            I18n.tr("Couldn''t save the GeoJSON files:\n{0}", String.valueOf(cause.getMessage())),
                            "BetterWorkspace", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        showLater.start();
        worker.execute();
    }

    private static void showProgress(JDialog progress, int done, int total) {
        if (!progress.isDisplayable()) {
            return; // not shown yet, or already closed
        }
        ProgressDialog.setMessage(progress, I18n.tr("Saving GeoJSON file {0} of {1}...", Math.min(done + 1, total), total));
        ProgressDialog.setProgress(progress, done, total);
    }

    private static void showResult(Saved saved, int total, Path folder, boolean cancelled) {
        if (saved.error() != null) {
            Logging.warn(saved.error());
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    I18n.tr("Couldn''t save {0}:\n{1}", saved.failedFile(), String.valueOf(saved.error().getMessage()))
                            + "\n\n" + I18n.trn("{0} of {1} file was saved to {2} before that.",
                                    "{0} of {1} files were saved to {2} before that.", total, saved.written(), total, folder),
                    "BetterWorkspace", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (saved.written() == 0 && !cancelled) {
            warn(I18n.tr("None of the areas has a usable outline (their ways don''t form closed rings), "
                    + "so nothing was saved."));
            return;
        }
        String message = cancelled
                ? I18n.trn("Saved {0} of {1} GeoJSON file to {2} before you cancelled.",
                        "Saved {0} of {1} GeoJSON files to {2} before you cancelled.", total, saved.written(), total, folder)
                : I18n.trn("Saved {0} GeoJSON file to {1}", "Saved {0} GeoJSON files to {1}",
                        saved.written(), saved.written(), folder);
        if (saved.skipped() > 0) {
            message += "\n" + I18n.trn("{0} area without a usable outline was left out.",
                    "{0} areas without a usable outline were left out.", saved.skipped(), saved.skipped());
        }
        new Notification(message + " (BetterWorkspace)")
                .setIcon(cancelled || saved.skipped() > 0 ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE)
                .setDuration(Notification.TIME_LONG)
                .show();
    }

    private static void warn(String message) {
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(), message, "BetterWorkspace",
                JOptionPane.WARNING_MESSAGE);
    }
}
