package org.openstreetmap.josm.plugins.betterworkspace;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.paint.relations.Multipolygon;
import org.openstreetmap.josm.tools.I18n;

/**
 * Reading areas - closed ways and multipolygons - out of a JOSM selection, for the actions that work
 * on areas: Find HOT TM projects, Split area into equal parts, Save areas as separate GeoJSON files.
 */
final class AreaSelection {

    private AreaSelection() {
    }

    /**
     * The areas among {@code selected}: closed ways and multipolygons, in selection order. Ways that
     * are members of a selected multipolygon are left out - the multipolygon already covers them, and
     * an inner way would otherwise fill its own hole back in.
     */
    static List<OsmPrimitive> areasIn(Collection<? extends OsmPrimitive> selected) {
        Set<Relation> multipolygons = new HashSet<>();
        for (OsmPrimitive p : selected) {
            if (p instanceof Relation r && r.isMultipolygon()) {
                multipolygons.add(r);
            }
        }
        List<OsmPrimitive> areas = new ArrayList<>();
        for (OsmPrimitive p : selected) {
            if (p instanceof Way w) {
                if (w.isClosed() && w.getNodesCount() >= 4 && !isMemberOfAny(w, multipolygons)) {
                    areas.add(w);
                }
            } else if (p instanceof Relation r && multipolygons.contains(r)) {
                areas.add(r);
            }
        }
        return areas;
    }

    /**
     * The rings of one area - a closed way's one ring, or a multipolygon's outer and inner rings - each
     * a list of {lon, lat}. Throws {@link IllegalStateException} with a message for the user if a
     * multipolygon isn't fully downloaded. Empty if {@code area} isn't an area.
     */
    static List<List<double[]>> polygonOf(OsmPrimitive area) {
        List<List<double[]>> rings = new ArrayList<>();
        if (area instanceof Way w) {
            if (w.isClosed() && w.getNodesCount() >= 4) {
                rings.add(ring(w.getNodes()));
            }
        } else if (area instanceof Relation r && r.isMultipolygon()) {
            checkComplete(r);
            Multipolygon mp = new Multipolygon(r);
            for (Multipolygon.PolyData polygon : mp.getOuterPolygons()) {
                if (polygon.isClosed()) rings.add(ring(polygon.getNodes()));
            }
            for (Multipolygon.PolyData polygon : mp.getInnerPolygons()) {
                if (polygon.isClosed()) rings.add(ring(polygon.getNodes()));
            }
        }
        return rings;
    }

    /** Throws {@link IllegalStateException} with a message for the user if {@code r} isn't fully downloaded. */
    static void checkComplete(Relation r) {
        if (r.hasIncompleteMembers()) {
            String name = nameOf(r);
            throw new IllegalStateException(name != null
                    ? I18n.tr("The selected multipolygon \"{0}\" isn''t fully downloaded. Download its members "
                            + "first (right-click it in the Relations panel, Download members), then try again.", name)
                    : I18n.tr("A selected multipolygon isn''t fully downloaded. Download its members first "
                            + "(right-click it in the Relations panel, Download members), then try again."));
        }
    }

    /** The name tag, or else a "Name"/"NAME" key - common in boundaries imported from GIS files. Null if none. */
    static String nameOf(OsmPrimitive p) {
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

    static boolean isMemberOfAny(Way w, Set<Relation> relations) {
        for (OsmPrimitive referrer : w.getReferrers()) {
            if (referrer instanceof Relation r && relations.contains(r)) {
                return true;
            }
        }
        return false;
    }

    /** {lon, lat} of each node whose position is known. */
    static List<double[]> ring(List<Node> nodes) {
        List<double[]> ring = new ArrayList<>();
        for (Node n : nodes) {
            if (n.isLatLonKnown()) {
                ring.add(new double[] {n.lon(), n.lat()});
            }
        }
        return ring;
    }
}
