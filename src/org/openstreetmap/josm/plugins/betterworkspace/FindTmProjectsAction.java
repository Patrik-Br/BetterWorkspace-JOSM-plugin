package org.openstreetmap.josm.plugins.betterworkspace;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.DownloadPolicy;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.UploadPolicy;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.paint.relations.Multipolygon;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * "Find HOT TM projects": loads every published and archived HOT Tasking Manager project whose
 * area of interest overlaps the selected area(s) as a new layer - each project's AOI tagged with
 * its name, status, organisation, dates and progress - with an optional CSV export that also has
 * priority, difficulty, country and how much of each project overlaps (see
 * {@link TmProjectSearch#CSV_ONLY}). With a TM API token set (see {@link SetTmApiTokenAction}), private
 * projects the user can access and draft projects they manage are searched too. How projects are found is explained in
 * {@link TmProjectSearch}.
 */
final class FindTmProjectsAction extends JosmAction {

    /** JOSM's own preference for the folder its file dialogs open in. */
    private static final String PREF_LAST_DIRECTORY = "lastDirectory";

    /** One search at a time, so TM never gets two searches' requests at once from the same JOSM. */
    private static final AtomicBoolean SEARCHING = new AtomicBoolean();

    FindTmProjectsAction() {
        super(I18n.tr("Find HOT TM projects"), "betterworkspace/tm-find-projects",
                I18n.tr("Find every published and archived HOT Tasking Manager project whose area overlaps the "
                        + "selected area, and load them as a new layer (BetterWorkspace)"),
                Shortcut.registerShortcut("betterworkspace:tmfindprojects",
                        I18n.tr("Find HOT TM projects - BetterWorkspace"), KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                true, "betterworkspace:tmfindprojects", false);
    }

    /** The selected area(s), ready to search, and a name for the layer and CSV file (null if there's no single name). */
    private record Selection(TmProjectSearch.SearchArea area, String name) {
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = MainApplication.getLayerManager().getActiveDataSet();
        Selection selection;
        try {
            selection = ds == null ? null : readSelection(ds.getSelected());
        } catch (IllegalStateException ex) {
            warn(ex.getMessage());
            return;
        }
        if (selection == null) {
            warn(I18n.tr("Select one or more areas first - closed ways or multipolygons. "
                    + "The search finds HOT TM projects that overlap them."));
            return;
        }
        if (!SEARCHING.compareAndSet(false, true)) {
            warn(I18n.tr("A HOT TM project search is still running. Wait for it to finish, or cancel it, "
                    + "then try again."));
            return;
        }
        try {
            startSearch(selection);
        } catch (RuntimeException ex) {
            SEARCHING.set(false);
            throw ex;
        }
    }

    // =====================================================================
    //  Selection
    // =====================================================================

    /**
     * Closed ways and multipolygons in the selection, combined into one search area. Ways that are
     * members of a selected multipolygon are skipped (the multipolygon already covers them, and an
     * inner way would otherwise fill its own hole back in). Null if nothing usable is selected.
     */
    private static Selection readSelection(Collection<OsmPrimitive> selected) {
        Set<Relation> multipolygons = new HashSet<>();
        for (OsmPrimitive p : selected) {
            if (p instanceof Relation r && r.isMultipolygon()) {
                multipolygons.add(r);
            }
        }
        List<List<List<double[]>>> polygons = new ArrayList<>();
        List<OsmPrimitive> used = new ArrayList<>();
        for (OsmPrimitive p : selected) {
            List<List<double[]>> rings = new ArrayList<>();
            if (p instanceof Way w) {
                if (!w.isClosed() || w.getNodesCount() < 4 || isMemberOfAny(w, multipolygons)) {
                    continue;
                }
                rings.add(ring(w.getNodes()));
            } else if (p instanceof Relation r && multipolygons.contains(r)) {
                if (r.hasIncompleteMembers()) {
                    String name = nameOf(r);
                    throw new IllegalStateException(name != null
                            ? I18n.tr("The selected multipolygon \"{0}\" isn''t fully downloaded. Download its members "
                                    + "first (right-click it in the Relations panel, Download members), then try again.", name)
                            : I18n.tr("A selected multipolygon isn''t fully downloaded. Download its members first "
                                    + "(right-click it in the Relations panel, Download members), then try again."));
                }
                Multipolygon mp = new Multipolygon(r);
                for (Multipolygon.PolyData polygon : mp.getOuterPolygons()) {
                    if (polygon.isClosed()) rings.add(ring(polygon.getNodes()));
                }
                for (Multipolygon.PolyData polygon : mp.getInnerPolygons()) {
                    if (polygon.isClosed()) rings.add(ring(polygon.getNodes()));
                }
            }
            if (!rings.isEmpty()) {
                polygons.add(rings);
                used.add(p);
            }
        }
        TmProjectSearch.SearchArea area = TmProjectSearch.SearchArea.of(polygons);
        if (area == null) {
            return null;
        }
        return new Selection(area, used.size() == 1 ? nameOf(used.get(0)) : null);
    }

    /** The name tag, or else a "Name"/"NAME" key - common in boundaries imported from GIS files. */
    private static String nameOf(OsmPrimitive p) {
        String name = p.getName();
        if (name == null) {
            for (String key : p.keySet()) {
                if (key.equalsIgnoreCase("name")) {
                    name = p.get(key);
                    break;
                }
            }
        }
        return name == null || name.isBlank() ? null : name.trim();
    }

    private static boolean isMemberOfAny(Way w, Set<Relation> relations) {
        for (OsmPrimitive referrer : w.getReferrers()) {
            if (referrer instanceof Relation r && relations.contains(r)) {
                return true;
            }
        }
        return false;
    }

    private static List<double[]> ring(List<Node> nodes) {
        List<double[]> ring = new ArrayList<>();
        for (Node n : nodes) {
            if (n.isLatLonKnown()) {
                ring.add(new double[] {n.lon(), n.lat()});
            }
        }
        return ring;
    }

    // =====================================================================
    //  Search (in the background, with progress and Cancel)
    // =====================================================================

    private static void startSearch(Selection selection) {
        AtomicBoolean cancelled = new AtomicBoolean();
        JDialog[] holder = new JDialog[1];
        JDialog progress = ProgressDialog.build(I18n.tr("Downloading the list of HOT TM projects..."), () -> {
            cancelled.set(true);
            holder[0].dispose();
        });
        holder[0] = progress;
        String auth = TmApiToken.authorizationHeader();
        SwingWorker<Found, Void> worker = new SwingWorker<>() {
            @Override
            protected Found doInBackground() throws Exception {
                TmProjectSearch.Result result = TmProjectSearch.search(selection.area(), auth, cancelled::get,
                        (done, total) -> SwingUtilities.invokeLater(() -> showProgress(progress, done, total)),
                        count -> confirmLargeSearch(progress, count, cancelled));
                // Built here rather than on the UI thread: a large AOI can have tens of thousands of points.
                DataSet data = result.projects.isEmpty() || cancelled.get() ? null : TmProjectSearch.toDataSet(result.projects);
                return new Found(result, data);
            }

            @Override
            protected void done() {
                SEARCHING.set(false);
                progress.dispose();
                if (cancelled.get()) {
                    return;
                }
                try {
                    Found found = get();
                    showResult(found.result(), found.data(), selection);
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (cause instanceof TmProjectSearch.AreaTooBigException tooBig) {
                        warn(I18n.tr("The selected area is too big for this search: it would have to check {0} HOT TM "
                                + "projects one at a time. To keep the load on the Tasking Manager low, one search "
                                + "checks at most {1}. Select a smaller area.", tooBig.candidates,
                                TmProjectSearch.MAX_CANDIDATES));
                        return;
                    }
                    Logging.warn(cause);
                    JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                            I18n.tr("Couldn''t search the HOT Tasking Manager projects:\n{0}", cause.getMessage()),
                            "BetterWorkspace", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        progress.setVisible(true);
        worker.execute();
    }

    /**
     * Asks, from the search thread, whether to go on with a search that has {@code count} projects to
     * check - it takes minutes and as many requests to TM. Answering No cancels the search.
     */
    private static boolean confirmLargeSearch(JDialog progress, int count, AtomicBoolean cancelled) {
        // About a second per project: its outline, then its details if it overlaps (2 requests a second).
        int minutes = Math.max(1, (count + 59) / 60);
        boolean[] go = new boolean[1];
        try {
            SwingUtilities.invokeAndWait(() -> go[0] = progress.isDisplayable()
                    && JOptionPane.showConfirmDialog(progress, I18n.tr("This search has to check {0} HOT TM projects "
                            + "one at a time, which takes up to about {1} minutes. To keep the load on the Tasking "
                            + "Manager low, search a smaller area if you can.\n\nContinue?", count, minutes),
                            "BetterWorkspace", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE)
                            == JOptionPane.YES_OPTION);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException e) {
            Logging.warn(e);
        }
        if (!go[0]) {
            cancelled.set(true);
        }
        return go[0];
    }

    private static void showProgress(JDialog progress, int done, int total) {
        if (!progress.isDisplayable()) {
            return; // already closed (cancelled) - don't bring the taskbar progress back
        }
        ProgressDialog.setMessage(progress, done < total
                ? I18n.tr("Checking HOT TM project {0} of {1}...", done + 1, total)
                : I18n.tr("Preparing the results..."));
        ProgressDialog.setProgress(progress, done, total);
    }

    // =====================================================================
    //  Results: layer, summary dialog, CSV
    // =====================================================================

    /** What the background search hands to the UI thread: the results and, if any project was found, the layer's data. */
    private record Found(TmProjectSearch.Result result, DataSet data) {
    }

    private static void showResult(TmProjectSearch.Result result, DataSet data, Selection selection) {
        List<TmProjectSearch.ProjectResult> projects = result.projects;
        if (projects.isEmpty() || data == null) {
            boolean incomplete = result.notChecked > 0 || !result.failed.isEmpty();
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(), (incomplete
                    ? I18n.tr("No overlapping HOT TM projects were found, but not every project could be checked.")
                    : result.tokenUsed
                            ? I18n.tr("No published, archived or draft HOT TM projects overlap the selected area.")
                            : I18n.tr("No published or archived HOT TM projects overlap the selected area.")) + notes(result),
                    "BetterWorkspace", incomplete ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        // Project outlines aren't OSM data: never upload them, and never download OSM data into this layer.
        data.setUploadPolicy(UploadPolicy.BLOCKED);
        data.setDownloadPolicy(DownloadPolicy.BLOCKED);
        String layerName = selection.name() == null
                ? I18n.tr("HOT TM projects")
                : I18n.tr("HOT TM projects – {0}", selection.name());
        BwMapPaintStyles.ensureActive(); // draws the projects: colored outlines and labels
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(data, layerName, null));

        int published = count(projects, "status", "PUBLISHED");
        int archived = count(projects, "status", "ARCHIVED");
        int drafts = count(projects, "status", "DRAFT");
        int inside = count(projects, "fully_inside", "yes");
        String message = (drafts > 0
                ? I18n.trn(
                        "Found {0} HOT TM project overlapping the selected area ({1} published, {2} archived, {3} draft).",
                        "Found {0} HOT TM projects overlapping the selected area ({1} published, {2} archived, {3} draft).",
                        projects.size(), projects.size(), published, archived, drafts)
                : I18n.trn(
                        "Found {0} HOT TM project overlapping the selected area ({1} published, {2} archived).",
                        "Found {0} HOT TM projects overlapping the selected area ({1} published, {2} archived).",
                        projects.size(), projects.size(), published, archived))
                + "\n" + I18n.trn("{0} of them lies fully inside it.", "{0} of them lie fully inside it.", inside, inside)
                + "\n\n" + I18n.tr("They''re in the new layer \"{0}\".", layerName)
                + notes(result);
        Object[] options = {I18n.tr("Save as CSV..."), I18n.tr("Close")};
        int choice = JOptionPane.showOptionDialog(MainApplication.getMainFrame(), message,
                I18n.tr("BetterWorkspace – HOT TM projects"), JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, options, options[0]);
        if (choice == 0) {
            saveCsv(projects, selection.name());
        }
    }

    /** Extra lines for the results dialog: what happened with the token, and projects TM didn't answer for. */
    private static String notes(TmProjectSearch.Result result) {
        StringBuilder notes = new StringBuilder();
        if (result.tokenRejected) {
            notes.append("\n\n").append(I18n.tr("TM didn''t accept your HOT TM API token (it may have expired), "
                    + "so private and draft projects weren''t searched. You can replace it via More tools → BetterWorkspace "
                    + "→ Set HOT TM API Token..."));
        } else if (result.tokenUsed) {
            notes.append("\n\n").append(I18n.tr(
                    "With your HOT TM API token, private projects you can access and draft projects you manage "
                    + "were searched too ({0} private, {1} draft found).",
                    count(result.projects, "private", "yes"), count(result.projects, "status", "DRAFT")));
        }
        if (!result.failed.isEmpty()) {
            String ids = result.failed.stream().limit(10).map(id -> "#" + id).collect(Collectors.joining(", "))
                    + (result.failed.size() > 10 ? ", ..." : "");
            notes.append("\n\n").append(I18n.trn(
                    "{0} project couldn''t be checked because TM didn''t return its data ({1}). Search again later to include it.",
                    "{0} projects couldn''t be checked because TM didn''t return their data ({1}). Search again later to include them.",
                    result.failed.size(), result.failed.size(), ids));
        }
        if (result.notChecked > 0) {
            notes.append("\n\n").append(I18n.trn(
                    "TM kept failing or asked to slow down, so the search stopped early: {0} more project wasn''t "
                    + "checked. The results are incomplete - search again later.",
                    "TM kept failing or asked to slow down, so the search stopped early: {0} more projects weren''t "
                    + "checked. The results are incomplete - search again later.",
                    result.notChecked, result.notChecked));
        }
        return notes.toString();
    }

    private static int count(List<TmProjectSearch.ProjectResult> projects, String key, String value) {
        return (int) projects.stream().filter(p -> value.equals(p.properties().get(key))).count();
    }

    private static void saveCsv(List<TmProjectSearch.ProjectResult> projects, String areaName) {
        JFileChooser chooser = new JFileChooser(Config.getPref().get(PREF_LAST_DIRECTORY, null));
        chooser.setDialogTitle(I18n.tr("Save HOT TM projects as CSV"));
        chooser.setFileFilter(new FileNameExtensionFilter(I18n.tr("CSV files (*.csv)"), "csv"));
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), defaultFileName(areaName)));
        while (chooser.showSaveDialog(MainApplication.getMainFrame()) == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) {
                file = new File(file.getPath() + ".csv");
            }
            if (file.exists() && JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
                    I18n.tr("{0} already exists. Replace it?", file.getName()), "BetterWorkspace",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
                continue;
            }
            try {
                TmProjectSearch.writeCsv(file.toPath(), projects);
                Config.getPref().put(PREF_LAST_DIRECTORY, file.getParent());
                new Notification(I18n.trn("Saved {0} HOT TM project to {1} (BetterWorkspace)",
                        "Saved {0} HOT TM projects to {1} (BetterWorkspace)", projects.size(), projects.size(), file.getName()))
                        .setIcon(JOptionPane.INFORMATION_MESSAGE)
                        .show();
            } catch (IOException ex) {
                Logging.warn(ex);
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                        I18n.tr("Couldn''t save {0}:\n{1}", file.getName(), ex.getMessage()),
                        "BetterWorkspace", JOptionPane.ERROR_MESSAGE);
            }
            return;
        }
    }

    /** e.g. {@code Wadi_Fira_TM_projects_20261210.csv}, or {@code TM_projects_20261210.csv} without an area name. */
    static String defaultFileName(String areaName) {
        String prefix = areaName == null ? "" : areaName.replaceAll("[^\\p{L}\\p{N}_-]+", "_").replaceAll("^_+|_+$", "");
        if (prefix.length() > 60) {
            prefix = prefix.substring(0, 60);
        }
        return (prefix.isEmpty() ? "" : prefix + "_") + "TM_projects_"
                + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + ".csv";
    }

    private static void warn(String message) {
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(), message, "BetterWorkspace",
                JOptionPane.WARNING_MESSAGE);
    }
}
