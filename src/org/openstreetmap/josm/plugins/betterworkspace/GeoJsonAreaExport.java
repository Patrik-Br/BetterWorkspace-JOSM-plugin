package org.openstreetmap.josm.plugins.betterworkspace;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.visitor.paint.relations.Multipolygon;

import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonWriter;
import jakarta.json.JsonWriterFactory;
import jakarta.json.spi.JsonProvider;
import jakarta.json.stream.JsonGenerator;

/**
 * "Save areas as separate GeoJSON files": one file per area (closed way or multipolygon), each a
 * FeatureCollection with one Polygon or MultiPolygon feature and the area's tags as properties.
 *
 * <p>Written here rather than by JOSM's own GeoJSON export, which saves a closed way as a LineString
 * unless the map style draws it as an area - so e.g. a way tagged only with a name would show up as
 * a line in QGIS. No Swing, so it can be tested on its own.
 */
final class GeoJsonAreaExport {

    /** A plain decimal number without leading zeros or exponent - written as a JSON number, like JOSM does. */
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9]\\d{0,14})(\\.\\d{1,15})?");
    /** Characters Windows doesn't allow in file names, and control characters. */
    private static final Pattern UNSAFE = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");
    private static final Pattern RESERVED = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM\\d|LPT\\d)(\\..*)?");
    private static final int MAX_NAME_LENGTH = 100;
    /**
     * Looked up once: the static {@code jakarta.json.Json.create...} methods search for the JSON provider
     * on every call - one per coordinate here - which made saving a few thousand areas take many minutes.
     */
    private static final JsonProvider JSON = JsonProvider.provider();
    private static final JsonWriterFactory PRETTY = JSON.createWriterFactory(Map.of(JsonGenerator.PRETTY_PRINTING, true));

    private GeoJsonAreaExport() {
    }

    /**
     * A file name for each of {@code areas}, in the same order, from the area's name - unique within
     * the batch (case ignored): {@code Wadi_Fira_part_03_of_10.geojson}, {@code area_1.geojson} for an
     * unnamed area, {@code Same_2.geojson} for a repeated name. Only reads tags, so it's quick.
     */
    static List<String> fileNames(List<OsmPrimitive> areas) {
        List<String> names = new ArrayList<>(areas.size());
        Set<String> used = new HashSet<>();
        int unnamed = 0;
        for (OsmPrimitive area : areas) {
            String base = safeFileName(AreaSelection.nameOf(area));
            if (base == null) {
                base = "area_" + (++unnamed);
            }
            String name = base;
            for (int k = 2; !used.add(name.toLowerCase(Locale.ROOT)); k++) {
                name = base + "_" + k;
            }
            names.add(name + ".geojson");
        }
        return names;
    }

    /**
     * One area's file contents: a FeatureCollection with one Polygon or MultiPolygon feature, its
     * properties the area's tags. Null if the area has no usable ring (e.g. a multipolygon whose ways
     * don't close). Throws {@link IllegalStateException} with a message for the user if a multipolygon
     * isn't fully downloaded.
     */
    static String json(OsmPrimitive area) {
        JsonObject geometry = geometryOf(area);
        return geometry == null ? null : featureCollection(area, geometry);
    }

    /** Writes one file into {@code folder}, replacing a file of the same name. */
    static void write(Path folder, String fileName, String json) throws IOException {
        Files.writeString(folder.resolve(fileName), json, StandardCharsets.UTF_8);
    }

    /** Which of {@code fileNames} already exist in {@code folder}. */
    static List<String> existing(Path folder, List<String> fileNames) {
        List<String> existing = new ArrayList<>();
        for (String name : fileNames) {
            if (Files.exists(folder.resolve(name))) {
                existing.add(name);
            }
        }
        return existing;
    }

    // =====================================================================
    //  Geometry
    // =====================================================================

    /** Polygon (one outer ring, with its holes) or MultiPolygon (several), or null if there's no usable ring. */
    static JsonObject geometryOf(OsmPrimitive area) {
        // Each polygon: its outer ring, then its holes - each ring a list of {lon, lat}.
        List<List<List<double[]>>> polygons = new ArrayList<>();
        if (area instanceof Way w) {
            List<double[]> outer = closedRing(w.getNodes());
            if (outer != null) {
                polygons.add(List.of(outer));
            }
        } else if (area instanceof Relation r && r.isMultipolygon()) {
            AreaSelection.checkComplete(r);
            for (Multipolygon.PolyData polygon : new Multipolygon(r).getCombinedPolygons()) {
                List<double[]> outer = polygon.isClosed() ? closedRing(polygon.getNodes()) : null;
                if (outer == null) {
                    continue;
                }
                List<List<double[]>> rings = new ArrayList<>();
                rings.add(outer);
                for (Multipolygon.PolyData inner : polygon.getInners()) {
                    List<double[]> hole = inner.isClosed() ? closedRing(inner.getNodes()) : null;
                    if (hole != null) {
                        rings.add(hole);
                    }
                }
                polygons.add(rings);
            }
        }
        if (polygons.isEmpty()) {
            return null;
        }
        if (polygons.size() == 1) {
            return JSON.createObjectBuilder().add("type", "Polygon").add("coordinates", polygonArray(polygons.get(0))).build();
        }
        JsonArrayBuilder coordinates = JSON.createArrayBuilder();
        for (List<List<double[]>> polygon : polygons) {
            coordinates.add(polygonArray(polygon));
        }
        return JSON.createObjectBuilder().add("type", "MultiPolygon").add("coordinates", coordinates).build();
    }

    /**
     * One polygon's rings, wound as RFC 7946 asks: the outer ring counter-clockwise, holes clockwise
     * (QGIS and most tools accept either, but some are strict).
     */
    private static JsonArrayBuilder polygonArray(List<List<double[]>> rings) {
        JsonArrayBuilder array = JSON.createArrayBuilder();
        for (int i = 0; i < rings.size(); i++) {
            List<double[]> ring = new ArrayList<>(rings.get(i));
            boolean counterClockwise = signedArea(ring) > 0;
            if (counterClockwise != (i == 0)) {
                Collections.reverse(ring);
            }
            JsonArrayBuilder points = JSON.createArrayBuilder();
            for (double[] p : ring) {
                points.add(JSON.createArrayBuilder().add(coordinate(p[0])).add(coordinate(p[1])));
            }
            array.add(points);
        }
        return array;
    }

    /** The ring's {lon, lat} points, closed (first point repeated at the end), or null if it has fewer than 3 points. */
    private static List<double[]> closedRing(List<Node> nodes) {
        List<double[]> ring = AreaSelection.ring(nodes);
        if (ring.size() > 1 && sameLonLat(ring.get(0), ring.get(ring.size() - 1))) {
            ring.remove(ring.size() - 1);
        }
        if (ring.size() < 3) {
            return null;
        }
        ring.add(ring.get(0));
        return ring;
    }

    private static boolean sameLonLat(double[] a, double[] b) {
        return a[0] == b[0] && a[1] == b[1];
    }

    /** Twice the signed area of a ring in plain lon/lat - only its sign matters: positive is counter-clockwise. */
    private static double signedArea(List<double[]> ring) {
        double sum = 0;
        for (int i = 0; i + 1 < ring.size(); i++) {
            double[] a = ring.get(i);
            double[] b = ring.get(i + 1);
            sum += a[0] * b[1] - b[0] * a[1];
        }
        return sum;
    }

    /** A coordinate to OSM's precision, 7 decimals. */
    private static BigDecimal coordinate(double value) {
        return BigDecimal.valueOf(Math.round(value * 1e7), 7);
    }

    // =====================================================================
    //  Feature and file name
    // =====================================================================

    private static String featureCollection(OsmPrimitive area, JsonObject geometry) {
        JsonObjectBuilder properties = JSON.createObjectBuilder();
        for (Map.Entry<String, String> tag : area.getKeys().entrySet()) {
            if (area instanceof Relation && "type".equals(tag.getKey())) {
                continue; // type=multipolygon is how JOSM stores it, not an attribute of the area
            }
            String value = tag.getValue();
            if (NUMBER.matcher(value).matches()) {
                properties.add(tag.getKey(), new BigDecimal(value));
            } else {
                properties.add(tag.getKey(), value);
            }
        }
        JsonObject feature = JSON.createObjectBuilder()
                .add("type", "Feature")
                .add("properties", properties)
                .add("geometry", geometry)
                .build();
        JsonObject collection = JSON.createObjectBuilder()
                .add("type", "FeatureCollection")
                .add("features", JSON.createArrayBuilder().add(feature))
                .build();
        StringWriter out = new StringWriter();
        try (JsonWriter writer = PRETTY.createWriter(out)) {
            writer.writeObject(collection);
        }
        return out.toString().strip() + "\n";
    }

    /**
     * A file name (without extension) from an area's name: characters Windows doesn't allow and runs of
     * spaces become "_", e.g. "Wadi Fira part 03 of 10" -> "Wadi_Fira_part_03_of_10". Null if nothing's left.
     */
    static String safeFileName(String name) {
        if (name == null) {
            return null;
        }
        String safe = UNSAFE.matcher(name).replaceAll("_").replaceAll("\\s+", "_").replaceAll("_{2,}", "_")
                .replaceAll("^[._]+|[._ ]+$", "");
        if (safe.length() > MAX_NAME_LENGTH) {
            safe = safe.substring(0, MAX_NAME_LENGTH).replaceAll("[._ ]+$", "");
        }
        if (safe.isEmpty()) {
            return null;
        }
        return RESERVED.matcher(safe).matches() ? "_" + safe : safe;
    }
}
