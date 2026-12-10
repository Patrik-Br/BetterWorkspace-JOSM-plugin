package org.openstreetmap.josm.plugins.betterworkspace.validation;

import java.util.LinkedHashSet;
import java.util.Set;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.tools.I18n;

/**
 * Flags nodes tagged place=* that aren't inside any landuse=residential area (closed way or
 * multipolygon relation; a node inside a multipolygon's hole counts as outside).
 * place=isolated_dwelling and place=locality are never flagged - they normally sit outside
 * residential areas.
 *
 * Uses DataSet.searchNodes() (JOSM's spatial index) scoped to each area's bounding box.
 * Ported from the Missing Maps 3rd pass validation rules (MM_3rdPassValidationRules.mapcss).
 */
public class PlaceNodeOutsideResidential extends BwTest {

    private static final int CODE = 80004;
    private static final Set<String> IGNORED_PLACES = Set.of("isolated_dwelling", "locality");
    private DataSet dataSet;

    public PlaceNodeOutsideResidential() {
        super("place-node-outside-residential",
              I18n.tr("BetterWorkspace: Place node outside residential area"),
              I18n.tr("Flags nodes tagged with place=* that aren't inside any landuse=residential area. "
                    + "place=isolated_dwelling and place=locality are not flagged."));
    }

    @Override
    public void startTest(ProgressMonitor monitor) {
        super.startTest(monitor);
        dataSet = null;
    }

    @Override
    public void visit(Way w) {
        if (shouldSkip()) return;
        if (dataSet == null) dataSet = w.getDataSet();
    }

    @Override
    public void visit(Node n) {
        if (shouldSkip()) return;
        if (dataSet == null && !n.isIncomplete()) dataSet = n.getDataSet();
    }

    @Override
    public void endTest() {
        if (!shouldSkip() && dataSet != null) {
            // Start with every candidate place node, then strike out each one found inside a residential area.
            Set<Node> outside = new LinkedHashSet<>();
            for (Node n : dataSet.getNodes()) {
                if (n.isDeleted() || n.getCoor() == null) continue;
                String place = n.get("place");
                if (place != null && !IGNORED_PLACES.contains(place)) outside.add(n);
            }
            if (!outside.isEmpty()) {
                for (BwLanduseArea area : BwLanduseArea.collectFromDataSet(dataSet)) {
                    if (!"residential".equals(area.tagValue)) continue;
                    for (Node n : dataSet.searchNodes(area.getBBox())) {
                        if (outside.contains(n) && area.containsPoint(n.lat(), n.lon())) outside.remove(n);
                    }
                    if (outside.isEmpty()) break;
                }
            }
            for (Node n : outside) {
                errors.add(TestError.builder(this, Severity.WARNING, CODE)
                        .message(I18n.tr("Place node outside residential area - BetterWorkspace"))
                        .primitives(n)
                        .build());
            }
        }
        dataSet = null;
        super.endTest();
    }
}
