package org.openstreetmap.josm.plugins.betterworkspace;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * "Split area into equal parts": cuts the selected area (a closed way or a multipolygon) into a
 * chosen number of parts of equal area - compact blocks, or vertical or horizontal strips - and
 * loads them as a new layer, one closed way or multipolygon per part. How the cuts are placed is explained in
 * {@link AreaSplitter}. The parts can then be saved one file each with
 * {@link SaveAreasGeoJsonAction}.
 */
final class SplitAreaAction extends JosmAction {

    private static final String PREF_PARTS = "betterworkspace.split.parts";
    private static final String PREF_SHAPE = "betterworkspace.split.shape";
    private static final String PREF_DIRECTION = "betterworkspace.split.direction";
    private static final String PREF_MULTIPOLYGON = "betterworkspace.split.multipolygon";
    private static final int DEFAULT_PARTS = 10;
    /** Smallest part worth making (km²) - below a few m² the parts would be lost in OSM's coordinate precision. */
    private static final double MIN_PART_KM2 = 1e-5;
    /** The progress dialog only appears if the split takes longer than this (ms) - most take a fraction of it. */
    private static final int PROGRESS_DELAY_MS = 400;

    SplitAreaAction() {
        super(I18n.tr("Split area into equal parts..."), "betterworkspace/split-area",
                I18n.tr("Split the selected area into parts of equal size - compact blocks or strips, cut "
                        + "north-south or east-west - as a new layer (BetterWorkspace)"),
                Shortcut.registerShortcut("betterworkspace:splitarea",
                        I18n.tr("Split area into equal parts - BetterWorkspace"), KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                true, "betterworkspace:splitarea", false);
    }

    /**
     * What to split - the area's rings of {lon, lat} - and how, as the user chose it. {@code baseName}
     * is null for "Part 01 of 10". See {@link AreaSplitter#toDataSet} for {@code alwaysMultipolygon}.
     */
    private record Request(List<List<double[]>> rings, int parts, AreaSplitter.Mode mode, String baseName,
            boolean alwaysMultipolygon) {
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DataSet ds = MainApplication.getLayerManager().getActiveDataSet();
        List<OsmPrimitive> areas = ds == null ? List.of() : AreaSelection.areasIn(ds.getSelected());
        if (areas.size() != 1) {
            warn(areas.isEmpty()
                    ? I18n.tr("Select the area to split first - one closed way or one multipolygon.")
                    : I18n.tr("Select only one area to split - one closed way or one multipolygon. "
                            + "{0} areas are selected.", areas.size()));
            return;
        }
        OsmPrimitive selected = areas.get(0);
        List<List<double[]>> rings;
        try {
            rings = AreaSelection.polygonOf(selected);
        } catch (IllegalStateException ex) {
            warn(ex.getMessage());
            return;
        }
        double km2 = AreaSplitter.areaKm2(rings);
        if (!(km2 > 0)) {
            warn(I18n.tr("The selected area has no usable outline (its ways don''t form a closed ring)."));
            return;
        }
        Request request = askOptions(rings, km2, AreaSelection.nameOf(selected));
        if (request != null) {
            startSplit(request);
        }
    }

    // =====================================================================
    //  Options dialog
    // =====================================================================

    /** Shows the options dialog; null if cancelled. The choices (except the name) are remembered. */
    private static Request askOptions(List<List<double[]>> rings, double km2, String areaName) {
        int savedParts = Config.getPref().getInt(PREF_PARTS, DEFAULT_PARTS);
        JSpinner parts = new JSpinner(new SpinnerNumberModel(
                Math.max(AreaSplitter.MIN_PARTS, Math.min(AreaSplitter.MAX_PARTS, savedParts)),
                AreaSplitter.MIN_PARTS, AreaSplitter.MAX_PARTS, 1));
        JRadioButton blocks = new JRadioButton(I18n.tr("Compact blocks"));
        JRadioButton strips = new JRadioButton(I18n.tr("Strips"));
        ButtonGroup shapeGroup = new ButtonGroup();
        shapeGroup.add(blocks);
        shapeGroup.add(strips);
        boolean stripsSaved = "strips".equals(Config.getPref().get(PREF_SHAPE, "blocks"));
        (stripsSaved ? strips : blocks).setSelected(true);
        JComboBox<String> direction = new JComboBox<>(new String[] {
            I18n.tr("vertical (side by side, west to east)"),
            I18n.tr("horizontal (stacked, north to south)")});
        direction.setSelectedIndex("horizontal".equals(Config.getPref().get(PREF_DIRECTION, "vertical")) ? 1 : 0);
        direction.setEnabled(stripsSaved);
        JTextField name = new JTextField(areaName == null ? "" : areaName, 28);
        JLabel example = new JLabel();
        JCheckBox multipolygon = new JCheckBox(I18n.tr("Make every part a separate multipolygon"),
                Config.getPref().getBoolean(PREF_MULTIPOLYGON, false));
        multipolygon.setToolTipText("<html>" + I18n.tr("Off: each part is a closed way with the tags. A part with a hole "
                + "or in several pieces is a multipolygon all the same.") + "<br>"
                + I18n.tr("On: each part is a separate multipolygon - then JOSM''s own File → Save As GeoJSON saves them as "
                        + "polygons too.") + "<br>"
                + I18n.tr("Save areas as separate GeoJSON files saves polygons either way.") + "</html>");
        JLabel summary = new JLabel();

        Runnable update = () -> {
            int n = (Integer) parts.getValue();
            direction.setEnabled(strips.isSelected());
            summary.setText(I18n.tr("{0} km² → {1} parts of about {2} km² each",
                    formatKm2(km2), n, formatKm2(km2 / n)));
            example.setText(I18n.tr("e.g. \"{0}\"", AreaSplitter.partName(baseName(name.getText()), 1, n)));
        };
        parts.addChangeListener(ev -> update.run());
        blocks.addActionListener(ev -> update.run());
        strips.addActionListener(ev -> update.run());
        name.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent ev) {
                update.run();
            }

            @Override
            public void removeUpdate(DocumentEvent ev) {
                update.run();
            }

            @Override
            public void changedUpdate(DocumentEvent ev) {
                update.run();
            }
        });
        update.run();

        JPanel panel = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.anchor = GridBagConstraints.WEST;
        c.insets = new Insets(3, 0, 3, 8);
        c.gridx = 0;
        c.gridy = 0;
        panel.add(new JLabel(I18n.tr("Number of parts:")), c);
        c.gridx = 1;
        panel.add(parts, c);
        c.gridx = 0;
        c.gridy = 1;
        panel.add(new JLabel(I18n.tr("Shape:")), c);
        c.gridx = 1;
        panel.add(blocks, c);
        c.gridy = 2;
        JPanel stripsRow = new JPanel(new GridBagLayout());
        stripsRow.add(strips);
        stripsRow.add(direction);
        panel.add(stripsRow, c);
        c.gridy = 3;
        panel.add(new JLabel(I18n.tr("Cuts always run north–south or east–west, whatever the area''s shape or rotation.")), c);
        c.gridx = 0;
        c.gridy = 4;
        panel.add(new JLabel(I18n.tr("Name the parts:")), c);
        c.gridx = 1;
        panel.add(name, c);
        c.gridy = 5;
        panel.add(example, c);
        c.gridy = 6;
        panel.add(multipolygon, c);
        c.gridx = 0;
        c.gridy = 7;
        c.gridwidth = 2;
        c.insets = new Insets(10, 0, 0, 0);
        panel.add(summary, c);

        Object[] options = {I18n.tr("Split"), I18n.tr("Cancel")};
        while (true) {
            int choice = JOptionPane.showOptionDialog(MainApplication.getMainFrame(), panel,
                    I18n.tr("BetterWorkspace – Split area into equal parts"), JOptionPane.DEFAULT_OPTION,
                    JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
            if (choice != 0) {
                return null;
            }
            try {
                parts.commitEdit(); // a number typed but not confirmed with Enter
            } catch (java.text.ParseException ex) {
                Logging.trace(ex); // not a valid number - the spinner keeps its last value
            }
            int n = (Integer) parts.getValue();
            if (km2 / n < MIN_PART_KM2) {
                warn(I18n.tr("The selected area is too small to split into {0} parts.", n));
                continue;
            }
            AreaSplitter.Mode mode = blocks.isSelected() ? AreaSplitter.Mode.BLOCKS
                    : direction.getSelectedIndex() == 1 ? AreaSplitter.Mode.HORIZONTAL_STRIPS
                    : AreaSplitter.Mode.VERTICAL_STRIPS;
            Config.getPref().putInt(PREF_PARTS, n);
            Config.getPref().put(PREF_SHAPE, blocks.isSelected() ? "blocks" : "strips");
            Config.getPref().put(PREF_DIRECTION, direction.getSelectedIndex() == 1 ? "horizontal" : "vertical");
            Config.getPref().putBoolean(PREF_MULTIPOLYGON, multipolygon.isSelected());
            return new Request(rings, n, mode, baseName(name.getText()), multipolygon.isSelected());
        }
    }

    private static String baseName(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String formatKm2(double km2) {
        return km2 >= 100 ? String.format("%,.0f", km2) : km2 >= 1 ? String.format("%,.1f", km2)
                : String.format("%,.4f", km2);
    }

    // =====================================================================
    //  Splitting (in the background, with progress and Cancel)
    // =====================================================================

    /** What the background split hands to the UI thread. */
    private record Split(List<AreaSplitter.Part> parts, DataSet data) {
    }

    private static void startSplit(Request request) {
        AtomicBoolean cancelled = new AtomicBoolean();
        JDialog[] holder = new JDialog[1];
        JDialog progress = ProgressDialog.build(I18n.tr("Splitting the area into {0} parts...", request.parts()), () -> {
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

        SwingWorker<Split, Void> worker = new SwingWorker<>() {
            @Override
            protected Split doInBackground() {
                List<AreaSplitter.Part> parts = AreaSplitter.split(request.rings(), request.parts(), request.mode(),
                        cancelled::get, (done, total) -> SwingUtilities.invokeLater(() -> {
                            if (progress.isDisplayable()) {
                                ProgressDialog.setProgress(progress, done, total);
                            }
                        }));
                return new Split(parts, AreaSplitter.toDataSet(parts, request.baseName(), request.alwaysMultipolygon()));
            }

            @Override
            protected void done() {
                showLater.stop();
                progress.dispose();
                if (cancelled.get()) {
                    return;
                }
                try {
                    Split split = get();
                    showResult(request, split);
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (cause instanceof CancellationException) {
                        return;
                    }
                    Logging.warn(cause);
                    JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                            I18n.tr("Couldn''t split the area:\n{0}", String.valueOf(cause.getMessage())),
                            "BetterWorkspace", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        showLater.start();
        worker.execute();
    }

    private static void showResult(Request request, Split split) {
        String layerName = request.baseName() == null
                ? I18n.tr("Split area – {0} parts", request.parts())
                : I18n.tr("{0} – {1} parts", request.baseName(), request.parts());
        MainApplication.getLayerManager().addLayer(new OsmDataLayer(split.data(), layerName, null));

        List<Integer> inPieces = new ArrayList<>();
        for (int i = 0; i < split.parts().size(); i++) {
            if (split.parts().get(i).outers().size() > 1) {
                inPieces.add(i + 1);
            }
        }
        String saveHint = I18n.tr("To save each part as its own GeoJSON file: BetterWorkspace → "
                + "Save areas as separate GeoJSON files...");
        if (inPieces.isEmpty()) {
            new Notification(I18n.tr("Split into {0} parts in the new layer \"{1}\".", request.parts(), layerName)
                    + "\n" + saveHint + " (BetterWorkspace)")
                    .setIcon(JOptionPane.INFORMATION_MESSAGE)
                    .setDuration(Notification.TIME_LONG)
                    .show();
            return;
        }
        String numbers = inPieces.stream().map(String::valueOf).collect(Collectors.joining(", "));
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                I18n.tr("Split into {0} parts in the new layer \"{1}\".", request.parts(), layerName) + "\n\n"
                        + I18n.trn("Part {1} is in more than one piece: a straight cut crossed the area''s border "
                                + "more than once there. It''s still one multipolygon, with the same area as the "
                                + "others. Another shape or number of parts may avoid this.",
                                "Parts {1} are in more than one piece: a straight cut crossed the area''s border "
                                + "more than once there. Each is still one multipolygon, with the same area as the "
                                + "others. Another shape or number of parts may avoid this.",
                                inPieces.size(), inPieces.size(), numbers)
                        + "\n\n" + saveHint,
                "BetterWorkspace", JOptionPane.INFORMATION_MESSAGE);
    }

    private static void warn(String message) {
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(), message, "BetterWorkspace",
                JOptionPane.WARNING_MESSAGE);
    }
}
