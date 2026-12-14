package org.openstreetmap.josm.plugins.betterworkspace;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

/**
 * "Split area into equal parts": cuts an area into a number of parts of equal area - as compact
 * blocks or as strips - and builds them as layer data. No Swing, so it can be tested on its own.
 *
 * <p>Every cut runs along a meridian or a parallel, so cutting is clipping the area's rings (in
 * longitude/latitude) at a constant longitude or latitude. That's done here rather than with
 * {@link java.awt.geom.Area}, whose outlines come back cut into many touching slivers for a detailed
 * border. Areas are measured on the WGS84 ellipsoid ({@link TmProjectSearch#ringTwiceArea}), so the
 * parts are equal in true area - horizontal strips far from the equator come out taller than ones
 * near it.
 *
 * <p>Each cut is placed by a root finder on "area west of (or north of) the cut line", which only
 * grows (or shrinks) as the line moves. Both sides of a cut get their points on the line from the
 * same edges, so they meet exactly along it.
 */
final class AreaSplitter {

    static final int MIN_PARTS = 2;
    static final int MAX_PARTS = 100;

    /** A cut is placed so the area on its side is within this share of one part's area of the target. */
    private static final double TOLERANCE = 1e-5;
    /** Most area evaluations for one cut - far more than the root finder needs. */
    private static final int MAX_EVALUATIONS = 60;
    /** A cut isn't placed more precisely than this (degrees, ~0.1 mm) - far below OSM's 1e-7°. */
    private static final double MIN_BRACKET_DEG = 1e-9;
    /** Rings smaller than this (m²) are slivers left where the area only touches a cut line - not part of the result. */
    private static final double MIN_RING_M2 = 1.0;

    /** The shape of the parts. */
    enum Mode {
        /** Halved again and again across the shorter cut - roughly square parts. */
        BLOCKS,
        /** Cut along meridians: strips side by side, numbered west to east. */
        VERTICAL_STRIPS,
        /** Cut along parallels: strips stacked, numbered north to south. */
        HORIZONTAL_STRIPS
    }

    /** One part: its outer rings and holes as lists of {lon, lat}, and its area. */
    record Part(List<List<double[]>> outers, List<List<double[]>> inners, double areaKm2) {
    }

    /** X: a cut along the meridian lon = c, its first side the west. Y: along the parallel lat = c, its first side the north. */
    private enum Axis { X, Y }

    /** A placed cut: where, the region on its first side and how big that is, and how long the cut is. */
    private record Cut(Axis axis, double c, List<List<double[]>> first, double firstKm2, double length) {
    }

    /** Central meridian for measuring areas. */
    private final double lon0;
    /** Shortens east-west lengths in degrees to match north-south ones, for comparing cut lengths. */
    private final double cosLat;
    private final BooleanSupplier cancelled;
    private final TmProjectSearch.Progress progress;
    private final int totalCuts;
    /** How far (km²) a cut may leave its side's area from the target: {@link #TOLERANCE} of one part. */
    private final double tolerance;
    private int cutsDone;
    private final List<List<List<double[]>>> pieces = new ArrayList<>();

    private AreaSplitter(double[] box, int parts, double totalKm2, BooleanSupplier cancelled,
            TmProjectSearch.Progress progress) {
        this.lon0 = (box[0] + box[2]) / 2;
        this.cosLat = Math.max(Math.cos(Math.toRadians((box[1] + box[3]) / 2)), 1e-6);
        this.cancelled = cancelled;
        this.progress = progress;
        this.totalCuts = parts - 1;
        this.tolerance = TOLERANCE * totalKm2 / parts;
    }

    /**
     * The area (km²) of an area given as rings of {lon, lat} - outer rings and holes, in any order and
     * direction, as {@link AreaSelection#polygonOf} returns them. Measured as the parts are.
     */
    static double areaKm2(List<List<double[]>> rings) {
        List<List<double[]>> region = normalize(rings);
        if (region.isEmpty()) {
            return 0;
        }
        double[] box = box(region);
        return km2(region, (box[0] + box[2]) / 2);
    }

    /**
     * Splits an area - rings of {lon, lat}, as for {@link #areaKm2} - into {@code parts} parts of
     * equal area, in their numbering order: blocks north before south and west before east, strips
     * west to east or north to south. Throws {@link CancellationException} once {@code cancelled}
     * says so.
     */
    static List<Part> split(List<List<double[]>> rings, int parts, Mode mode, BooleanSupplier cancelled,
            TmProjectSearch.Progress progress) {
        if (parts < 1) {
            throw new IllegalArgumentException("parts must be at least 1: " + parts);
        }
        List<List<double[]>> region = normalize(rings);
        if (region.isEmpty()) {
            throw new IllegalArgumentException("the area has no rings");
        }
        double[] box = box(region);
        double km2 = km2(region, (box[0] + box[2]) / 2);
        AreaSplitter splitter = new AreaSplitter(box, parts, km2, cancelled, progress);
        progress.update(0, splitter.totalCuts);
        switch (mode) {
            case BLOCKS -> splitter.blocks(region, km2, parts);
            case VERTICAL_STRIPS -> splitter.strips(region, km2, parts, Axis.X);
            case HORIZONTAL_STRIPS -> splitter.strips(region, km2, parts, Axis.Y);
        }
        List<Part> result = new ArrayList<>();
        for (List<List<double[]>> piece : splitter.pieces) {
            result.add(splitter.toPart(piece));
        }
        return result;
    }

    // =====================================================================
    //  Cutting
    // =====================================================================

    /** Halves the region (in proportion, for an odd count) across whichever cut is shorter, then each half again. */
    private void blocks(List<List<double[]>> region, double km2, int n) {
        if (n == 1) {
            pieces.add(region);
            return;
        }
        int firstCount = n / 2;
        double target = km2 * firstCount / n;
        Cut x = findCut(region, km2, Axis.X, target);
        Cut y = findCut(region, km2, Axis.Y, target);
        Cut cut = x.length() <= y.length() ? x : y;
        List<List<double[]>> second = clip(region, cut.axis(), cut.c(), false);
        cutDone();
        blocks(cut.first(), cut.firstKm2(), firstCount);
        blocks(second, km2(second, lon0), n - firstCount);
    }

    /** n-1 parallel cuts; each takes an equal share of what's left, so small errors don't add up. */
    private void strips(List<List<double[]>> region, double km2, int n, Axis axis) {
        List<List<double[]>> rest = region;
        double restKm2 = km2;
        for (int k = 0; k < n - 1; k++) {
            Cut cut = findCut(rest, restKm2, axis, restKm2 / (n - k));
            pieces.add(cut.first());
            rest = clip(rest, axis, cut.c(), false);
            restKm2 = km2(rest, lon0);
            cutDone();
        }
        pieces.add(rest);
    }

    /**
     * The cut line along {@code axis} that leaves {@code target} km² on its first side (west, or
     * north). The area on the first side changes steadily as the line moves, so Illinois regula falsi
     * - with a plain halving step every fourth try, in case it's slow - finds it in a handful of tries.
     */
    private Cut findCut(List<List<double[]>> region, double km2, Axis axis, double target) {
        double[] b = box(region);
        double lo = axis == Axis.X ? b[0] : b[1];
        double hi = axis == Axis.X ? b[2] : b[3];
        // f(c) = area on the first side - target. At the bounds it's known without measuring: west of
        // the west edge is nothing, north of the south edge is everything.
        double fLo = (axis == Axis.X ? 0 : km2) - target;
        double fHi = (axis == Axis.X ? km2 : 0) - target;
        double bestC = (lo + hi) / 2;
        List<List<double[]>> bestFirst = null;
        double bestKm2 = 0;
        double bestError = Double.POSITIVE_INFINITY;
        int retained = 0;
        for (int i = 0; i < MAX_EVALUATIONS; i++) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            double c = i % 4 == 3 ? (lo + hi) / 2 : (lo * fHi - hi * fLo) / (fHi - fLo);
            if (!(c > lo && c < hi)) {
                c = (lo + hi) / 2;
            }
            List<List<double[]>> first = clip(region, axis, c, true);
            double firstKm2 = km2(first, lon0);
            double f = firstKm2 - target;
            if (Math.abs(f) < bestError) {
                bestError = Math.abs(f);
                bestC = c;
                bestFirst = first;
                bestKm2 = firstKm2;
            }
            if (Math.abs(f) <= tolerance || hi - lo < MIN_BRACKET_DEG) {
                break;
            }
            // Keep the bracket [lo, hi] around the root. Illinois: when the same end is kept twice in a
            // row, halve its value so the next estimate moves past it.
            if ((f > 0) == (fHi > 0)) {
                hi = c;
                fHi = f;
                if (retained == -1) {
                    fLo /= 2;
                }
                retained = -1;
            } else {
                lo = c;
                fLo = f;
                if (retained == 1) {
                    fHi /= 2;
                }
                retained = 1;
            }
        }
        if (bestFirst == null) {
            bestFirst = clip(region, axis, bestC, true);
            bestKm2 = km2(bestFirst, lon0);
        }
        return new Cut(axis, bestC, bestFirst, bestKm2, cutLength(bestFirst, axis, bestC));
    }

    /** Length of {@code region}'s edges that lie on the cut line, in degrees of latitude - how long the cut is inside the area. */
    private double cutLength(List<List<double[]>> region, Axis axis, double c) {
        int coordinate = axis == Axis.X ? 0 : 1;
        double length = 0;
        for (List<double[]> ring : region) {
            double[] prev = ring.get(ring.size() - 1);
            for (double[] p : ring) {
                if (prev[coordinate] == c && p[coordinate] == c) {
                    length += axis == Axis.X ? Math.abs(p[1] - prev[1]) : Math.abs(p[0] - prev[0]) * cosLat;
                }
                prev = p;
            }
        }
        return length;
    }

    private void cutDone() {
        progress.update(++cutsDone, totalCuts);
    }

    // =====================================================================
    //  Clipping rings at a meridian or parallel
    // =====================================================================

    /** A run of a ring's points on the kept side: it starts where the ring crosses into that side and ends where it leaves. */
    private record Chain(List<double[]> points) {
        double[] entry() {
            return points.get(0);
        }

        double[] exit() {
            return points.get(points.size() - 1);
        }
    }

    /** Where a chain starts or ends on the cut line, and how far along the line that is. */
    private record End(double along, boolean exit, int chain) {
    }

    /**
     * The part of {@code region} on one side of a cut line: the first side is west of lon = c (X) or
     * north of lat = c (Y). Points exactly on the line count as the second side, so every point
     * belongs to one side only.
     *
     * <p>The region's rings run with the inside on their left (see {@link #normalize}). Rings fully on
     * the kept side stay as they are; the others are cut into chains, which are joined into rings
     * again along the cut line: on the first side going north (X) or east (Y), on the second side the
     * other way - the direction that keeps the inside on the left. Each chain's exit is joined to the
     * nearest entry ahead of it.
     *
     * <p>A ring edge lying exactly on the line (possible only on the second side, which keeps the
     * line's points) is left out and its ring cut there too - so e.g. a hole whose edge the cut runs
     * along becomes a notch in the outline, rather than a hole lying against the outline.
     */
    private static List<List<double[]>> clip(List<List<double[]>> region, Axis axis, double c, boolean first) {
        List<List<double[]>> result = new ArrayList<>();
        List<Chain> chains = new ArrayList<>();
        for (List<double[]> ring : region) {
            int n = ring.size();
            boolean[] kept = new boolean[n];
            int keptCount = 0;
            for (int i = 0; i < n; i++) {
                kept[i] = isFirstSide(ring.get(i), axis, c) == first;
                if (kept[i]) {
                    keptCount++;
                }
            }
            if (keptCount == 0) {
                continue;
            }
            boolean[] onLine = new boolean[n]; // edge i -> i+1 lies on the cut line
            boolean anyOnLine = false;
            if (!first) {
                for (int i = 0; i < n; i++) {
                    onLine[i] = isOnLine(ring.get(i), axis, c) && isOnLine(ring.get((i + 1) % n), axis, c);
                    anyOnLine |= onLine[i];
                }
            }
            if (keptCount == n && !anyOnLine) {
                result.add(ring);
                continue;
            }
            int start = 0; // an edge where a chain starts
            while (!onLine[start] && (kept[start] || !kept[(start + 1) % n])) {
                start++;
            }
            List<double[]> chain = null;
            for (int k = 0; k < n; k++) {
                int i = (start + k) % n;
                int j = (i + 1) % n;
                if (onLine[i]) {
                    if (chain != null) {
                        chains.add(new Chain(chain)); // it ends at point i, on the line
                    }
                    chain = new ArrayList<>();
                    chain.add(ring.get(j));
                } else if (!kept[i] && kept[j]) {
                    chain = new ArrayList<>();
                    chain.add(crossing(ring.get(i), ring.get(j), axis, c));
                    addPoint(chain, ring.get(j));
                } else if (kept[i] && kept[j]) {
                    addPoint(chain, ring.get(j));
                } else if (kept[i]) {
                    addPoint(chain, crossing(ring.get(i), ring.get(j), axis, c));
                    chains.add(new Chain(chain));
                    chain = null;
                }
            }
            if (chain != null) {
                chains.add(new Chain(chain)); // started after an edge on the line, and ends at the start of that edge
            }
        }
        if (!chains.isEmpty()) {
            joinAlongLine(chains, axis, first, result);
        }
        return result;
    }

    private static boolean isFirstSide(double[] p, Axis axis, double c) {
        return axis == Axis.X ? p[0] < c : p[1] > c;
    }

    private static boolean isOnLine(double[] p, Axis axis, double c) {
        return (axis == Axis.X ? p[0] : p[1]) == c;
    }

    /**
     * Where edge a-b crosses the cut line. Worked out the same way whichever way round the edge is
     * walked, so both sides of a cut get exactly the same point; an end lying on the line is used as is.
     */
    private static double[] crossing(double[] a, double[] b, Axis axis, double c) {
        int u = axis == Axis.X ? 0 : 1; // the coordinate fixed on the line
        int v = 1 - u;                  // the one along it
        if (a[u] > b[u] || (a[u] == b[u] && a[v] > b[v])) {
            double[] t = a;
            a = b;
            b = t;
        }
        double along;
        if (a[u] == c) {
            along = a[v];
        } else if (b[u] == c) {
            along = b[v];
        } else {
            along = a[v] + (c - a[u]) * (b[v] - a[v]) / (b[u] - a[u]);
            along = Math.max(Math.min(a[v], b[v]), Math.min(Math.max(a[v], b[v]), along));
        }
        double[] p = new double[2];
        p[u] = c;
        p[v] = along;
        return p;
    }

    /** Joins chains into rings along the cut line - see {@link #clip}. */
    private static void joinAlongLine(List<Chain> chains, Axis axis, boolean first, List<List<double[]>> result) {
        int v = axis == Axis.X ? 1 : 0;
        double direction = first ? 1 : -1;
        List<End> ends = new ArrayList<>(2 * chains.size());
        for (int i = 0; i < chains.size(); i++) {
            ends.add(new End(direction * chains.get(i).entry()[v], false, i));
            ends.add(new End(direction * chains.get(i).exit()[v], true, i));
        }
        // Along the line; where an exit and an entry meet at one point (the area touching the line
        // there), the exit comes first so the ring carries straight on through that point.
        ends.sort(Comparator.comparingDouble(End::along).thenComparing(e -> !e.exit()));
        int[] next = new int[chains.size()];
        Deque<End> waitingExits = new ArrayDeque<>();
        Deque<End> unmatchedEntries = new ArrayDeque<>();
        for (int g = 0; g < ends.size();) {
            int h = g + 1;
            while (h < ends.size() && ends.get(h).along() == ends.get(g).along()) {
                h++;
            }
            List<End> here = ends.subList(g, h);
            // A chain leaving and coming back at the same point (a ring touching the line there) closes
            // on itself: rings meeting at one point stay separate rings sharing a node - valid -
            // rather than becoming one ring that touches itself.
            Set<Integer> closed = new HashSet<>();
            if (here.size() > 1) {
                Set<Integer> exits = new HashSet<>();
                for (End end : here) {
                    if (end.exit()) {
                        exits.add(end.chain());
                    }
                }
                for (End end : here) {
                    if (!end.exit() && exits.contains(end.chain())) {
                        closed.add(end.chain());
                        next[end.chain()] = end.chain();
                    }
                }
            }
            for (End end : here) {
                if (closed.contains(end.chain())) {
                    continue;
                }
                if (end.exit()) {
                    waitingExits.add(end);
                } else if (!waitingExits.isEmpty()) {
                    next[waitingExits.poll().chain()] = end.chain();
                } else {
                    unmatchedEntries.add(end); // only for a broken (self-crossing) area
                }
            }
            g = h;
        }
        while (!waitingExits.isEmpty()) {
            next[waitingExits.poll().chain()] = unmatchedEntries.poll().chain();
        }
        boolean[] used = new boolean[chains.size()];
        for (int i = 0; i < chains.size(); i++) {
            List<double[]> ring = new ArrayList<>();
            for (int k = i; !used[k]; k = next[k]) {
                used[k] = true;
                for (double[] p : chains.get(k).points()) {
                    addPoint(ring, p);
                }
            }
            while (ring.size() > 1 && same(ring.get(0), ring.get(ring.size() - 1))) {
                ring.remove(ring.size() - 1);
            }
            if (ring.size() >= 3) {
                result.add(ring);
            }
        }
    }

    private static void addPoint(List<double[]> ring, double[] p) {
        if (ring.isEmpty() || !same(ring.get(ring.size() - 1), p)) {
            ring.add(p);
        }
    }

    private static boolean same(double[] a, double[] b) {
        return a[0] == b[0] && a[1] == b[1];
    }

    // =====================================================================
    //  Rings
    // =====================================================================

    /**
     * The rings ready for cutting: repeated points and empty rings dropped, outer rings turned
     * counter-clockwise and holes clockwise, so the inside is always on a ring's left. Which rings are
     * holes is told by nesting, as for even-odd filling: a ring inside an odd number of others is a hole.
     */
    static List<List<double[]>> normalize(List<List<double[]>> rings) {
        List<List<double[]>> clean = new ArrayList<>();
        for (List<double[]> ring : rings) {
            List<double[]> r = new ArrayList<>(ring.size());
            for (double[] p : ring) {
                addPoint(r, p);
            }
            while (r.size() > 1 && same(r.get(0), r.get(r.size() - 1))) {
                r.remove(r.size() - 1);
            }
            if (r.size() >= 3 && planarArea(r) != 0) {
                clean.add(r);
            }
        }
        double[][] boxes = new double[clean.size()][];
        for (int i = 0; i < clean.size(); i++) {
            boxes[i] = box(List.of(clean.get(i)));
        }
        for (int i = 0; i < clean.size(); i++) {
            int depth = 0;
            for (int j = 0; j < clean.size(); j++) {
                if (j != i && within(boxes[i], boxes[j]) && inside(clean.get(i), clean.get(j))) {
                    depth++;
                }
            }
            boolean hole = depth % 2 == 1;
            if ((planarArea(clean.get(i)) > 0) == hole) {
                Collections.reverse(clean.get(i));
            }
        }
        return clean;
    }

    /** Whether ring {@code r} lies inside ring {@code s}, decided by the first point of r not on s's border. */
    private static boolean inside(List<double[]> r, List<double[]> s) {
        for (double[] p : r) {
            int where = pointInRing(p, s);
            if (where != 0) {
                return where > 0;
            }
        }
        return false;
    }

    /** 1 if {@code p} is inside {@code ring}, -1 if outside, 0 if on its border. */
    private static int pointInRing(double[] p, List<double[]> ring) {
        boolean in = false;
        double[] prev = ring.get(ring.size() - 1);
        for (double[] q : ring) {
            double cross = (q[0] - prev[0]) * (p[1] - prev[1]) - (q[1] - prev[1]) * (p[0] - prev[0]);
            if (cross == 0 && p[0] >= Math.min(prev[0], q[0]) && p[0] <= Math.max(prev[0], q[0])
                    && p[1] >= Math.min(prev[1], q[1]) && p[1] <= Math.max(prev[1], q[1])) {
                return 0;
            }
            if ((q[1] > p[1]) != (prev[1] > p[1])
                    && p[0] < prev[0] + (p[1] - prev[1]) * (q[0] - prev[0]) / (q[1] - prev[1])) {
                in = !in;
            }
            prev = q;
        }
        return in ? 1 : -1;
    }

    /** Twice the signed area in plain lon/lat - only its sign is used: positive if counter-clockwise. */
    private static double planarArea(List<double[]> ring) {
        double sum = 0;
        double[] prev = ring.get(ring.size() - 1);
        for (double[] p : ring) {
            sum += prev[0] * p[1] - p[0] * prev[1];
            prev = p;
        }
        return sum;
    }

    /** {min lon, min lat, max lon, max lat} of the rings. */
    private static double[] box(List<List<double[]>> rings) {
        double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        for (List<double[]> ring : rings) {
            for (double[] p : ring) {
                box[0] = Math.min(box[0], p[0]);
                box[1] = Math.min(box[1], p[1]);
                box[2] = Math.max(box[2], p[0]);
                box[3] = Math.max(box[3], p[1]);
            }
        }
        return box;
    }

    private static boolean within(double[] inner, double[] outer) {
        return inner[0] >= outer[0] && inner[1] >= outer[1] && inner[2] <= outer[2] && inner[3] <= outer[3];
    }

    /** Area (km²) of a region whose rings run inside-on-the-left: holes come out negative and are taken off. */
    private static double km2(List<List<double[]>> region, double lon0) {
        double twice = 0;
        for (List<double[]> ring : region) {
            twice += TmProjectSearch.ringTwiceArea(ring, lon0);
        }
        return Math.max(twice, 0) / 2 / 1e6;
    }

    /** A piece as a part: outer rings and holes by their direction, slivers left out. */
    private Part toPart(List<List<double[]>> piece) {
        List<List<double[]>> outers = new ArrayList<>();
        List<List<double[]>> inners = new ArrayList<>();
        for (List<double[]> ring : piece) {
            double m2 = TmProjectSearch.ringTwiceArea(ring, lon0) / 2;
            if (Math.abs(m2) >= MIN_RING_M2) {
                (m2 > 0 ? outers : inners).add(ring);
            }
        }
        return new Part(outers, inners, km2(piece, lon0));
    }

    // =====================================================================
    //  Layer data
    // =====================================================================

    /**
     * The parts as layer data, one object per part, tagged {@code name} ("<base name> part 03 of 10"),
     * {@code part}, {@code parts} and {@code area_km2}:
     * <ul>
     * <li>with {@code alwaysMultipolygon}, a multipolygon relation with untagged member ways - so even
     * JOSM's own GeoJSON export saves it as a polygon (a closed way only is if the map style draws it as
     * an area);</li>
     * <li>otherwise a closed way - except a part with a hole or in several pieces, which can't be one
     * way and is a multipolygon all the same.</li>
     * </ul>
     *
     * <p>Neighbouring parts share their border nodes: positions are rounded to OSM's precision (1e-7°)
     * and each position gets one node. Where a later cut ends partway along an earlier cut, the node
     * is added to the earlier cut's edge too - cut edges run exactly north-south or east-west, so the
     * nodes on them are found by their longitude or latitude.
     */
    static DataSet toDataSet(List<Part> parts, String baseName, boolean alwaysMultipolygon) {
        DataSet data = new DataSet();
        NodeIndex index = new NodeIndex(data);
        List<List<List<NodeAt>>> outerRings = new ArrayList<>();
        List<List<List<NodeAt>>> innerRings = new ArrayList<>();
        for (Part part : parts) {
            outerRings.add(index.rings(part.outers()));
            innerRings.add(index.rings(part.inners()));
        }
        for (int i = 0; i < parts.size(); i++) {
            List<Way> outers = index.ways(outerRings.get(i));
            List<Way> inners = index.ways(innerRings.get(i));
            if (outers.isEmpty()) {
                continue;
            }
            OsmPrimitive part;
            if (!alwaysMultipolygon && outers.size() == 1 && inners.isEmpty()) {
                part = outers.get(0);
            } else {
                List<RelationMember> members = new ArrayList<>();
                outers.forEach(way -> members.add(new RelationMember("outer", way)));
                inners.forEach(way -> members.add(new RelationMember("inner", way)));
                Relation relation = new Relation();
                relation.put("type", "multipolygon");
                relation.setMembers(members);
                data.addPrimitive(relation);
                part = relation;
            }
            part.put("name", partName(baseName, i + 1, parts.size()));
            part.put("part", String.valueOf(i + 1));
            part.put("parts", String.valueOf(parts.size()));
            part.put("area_km2", String.format(Locale.ROOT, "%.3f", parts.get(i).areaKm2()));
        }
        return data;
    }

    /**
     * "Wadi Fira part 03 of 10", or "Part 03 of 10" without a base name - zero-padded, so files and
     * table rows sorted by name come out in order.
     */
    static String partName(String baseName, int number, int total) {
        String padded = String.format(Locale.ROOT, "%0" + String.valueOf(total).length() + "d", number);
        return (baseName == null ? "Part " : baseName + " part ") + padded + " of " + total;
    }

    /** A node and its position in units of 1e-7° (OSM's precision). */
    private record NodeAt(long lon, long lat, Node node) {
    }

    /** One node per position, findable by longitude and by latitude - see {@link #toDataSet}. */
    private static final class NodeIndex {
        private final DataSet data;
        private final Map<Long, NavigableMap<Long, NodeAt>> byLon = new HashMap<>();
        private final Map<Long, NavigableMap<Long, NodeAt>> byLat = new HashMap<>();

        NodeIndex(DataSet data) {
            this.data = data;
        }

        NodeAt at(double[] lonLat) {
            long lon = Math.round(lonLat[0] * 1e7);
            long lat = Math.round(lonLat[1] * 1e7);
            NavigableMap<Long, NodeAt> column = byLon.computeIfAbsent(lon, k -> new TreeMap<>());
            NodeAt existing = column.get(lat);
            if (existing != null) {
                return existing;
            }
            Node node = new Node(new LatLon(lat / 1e7, lon / 1e7));
            data.addPrimitive(node);
            NodeAt created = new NodeAt(lon, lat, node);
            column.put(lat, created);
            byLat.computeIfAbsent(lat, k -> new TreeMap<>()).put(lon, created);
            return created;
        }

        /** Each ring's points as shared nodes, with repeated points dropped. */
        List<List<NodeAt>> rings(List<List<double[]>> rings) {
            List<List<NodeAt>> result = new ArrayList<>();
            for (List<double[]> ring : rings) {
                List<NodeAt> nodes = new ArrayList<>();
                for (double[] p : ring) {
                    NodeAt n = at(p);
                    if (nodes.isEmpty() || nodes.get(nodes.size() - 1) != n) {
                        nodes.add(n);
                    }
                }
                while (nodes.size() > 1 && nodes.get(0) == nodes.get(nodes.size() - 1)) {
                    nodes.remove(nodes.size() - 1);
                }
                result.add(nodes);
            }
            return result;
        }

        /** A closed way along each ring that has at least 3 points - see {@link #way}. */
        List<Way> ways(List<List<NodeAt>> rings) {
            List<Way> ways = new ArrayList<>();
            for (List<NodeAt> ring : rings) {
                Way way = way(ring);
                if (way != null) {
                    ways.add(way);
                }
            }
            return ways;
        }

        /**
         * A closed way along {@code ring}, with every other node that lies on one of its north-south or
         * east-west edges added in order - so parts meeting at a T-junction share that node. Null if
         * the ring has fewer than 3 points.
         */
        Way way(List<NodeAt> ring) {
            List<Node> nodes = new ArrayList<>();
            for (int i = 0; i < ring.size(); i++) {
                NodeAt a = ring.get(i);
                NodeAt b = ring.get((i + 1) % ring.size());
                nodes.add(a.node());
                if (a.lon() == b.lon()) {
                    addBetween(nodes, byLon.get(a.lon()), a.lat(), b.lat());
                } else if (a.lat() == b.lat()) {
                    addBetween(nodes, byLat.get(a.lat()), a.lon(), b.lon());
                }
            }
            if (nodes.size() < 3) {
                return null;
            }
            nodes.add(nodes.get(0));
            Way way = new Way();
            way.setNodes(nodes);
            data.addPrimitive(way);
            return way;
        }

        /** Adds the nodes of {@code line} strictly between {@code from} and {@code to}, in that direction. */
        private static void addBetween(List<Node> nodes, NavigableMap<Long, NodeAt> line, long from, long to) {
            if (line == null || Math.abs(to - from) < 2) {
                return;
            }
            NavigableMap<Long, NodeAt> between = line.subMap(Math.min(from, to), false, Math.max(from, to), false);
            for (NodeAt n : (from < to ? between : between.descendingMap()).values()) {
                nodes.add(n.node());
            }
        }
    }
}
