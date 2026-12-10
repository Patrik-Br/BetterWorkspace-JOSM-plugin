package org.openstreetmap.josm.plugins.betterworkspace.validation;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.tools.I18n;

/**
 * Flags landuse=residential areas (closed ways or multipolygon relations) that contain no
 * node tagged place=* (any value). A node inside a multipolygon's hole doesn't count.
 *
 * Uses DataSet.searchNodes() (JOSM's spatial index) scoped to each area's bounding box.
 * Ported from the Missing Maps 3rd pass validation rules (MM_3rdPassValidationRules.mapcss).
 */
public class ResidentialWithoutPlaceNode extends BwTest {

    private static final int CODE = 80003;
    private DataSet dataSet;

    public ResidentialWithoutPlaceNode() {
        super("residential-without-place-node",
              I18n.tr("BetterWorkspace: Residential landuse without place node"),
              I18n.tr("Flags landuse=residential areas that don't contain any node tagged with place=*."));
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
            for (BwLanduseArea area : BwLanduseArea.collectFromDataSet(dataSet)) {
                if (!"residential".equals(area.tagValue)) continue;
                if (!containsPlaceNode(area)) {
                    errors.add(TestError.builder(this, Severity.WARNING, CODE)
                            .message(I18n.tr("Residential landuse without place node inside - BetterWorkspace"))
                            .primitives(area.primitive)
                            .build());
                }
            }
        }
        dataSet = null;
        super.endTest();
    }

    private boolean containsPlaceNode(BwLanduseArea area) {
        for (Node n : dataSet.searchNodes(area.getBBox())) {
            if (n.isDeleted() || n.getCoor() == null || !n.hasKey("place")) continue;
            if (area.containsPoint(n.lat(), n.lon())) return true;
        }
        return false;
    }
}
