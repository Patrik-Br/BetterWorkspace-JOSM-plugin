package org.openstreetmap.josm.plugins.betterworkspace;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.tools.Logging;

/**
 * The logic behind "Find HOT TM projects" ({@link FindTmProjectsAction}), kept free of any UI so it
 * can be tested on its own: which HOT Tasking Manager projects' areas of interest (AOIs) overlap a
 * search area.
 *
 * <p>The TM API has no public "projects in this area" query: its project list only gives each
 * project's centre point, and each outline needs its own request. A centre-distance cut-off alone
 * misses projects split into scattered parts or very large ones, so candidates come from the
 * bundled index of every public project's bounding box ({@code data/betterworkspace/tm-aoi-index.csv},
 * built by {@code tools/UpdateTmAoiIndex.java}): only projects whose box touches the search area's box
 * are fetched and tested exactly. Projects that aren't in the index - newer than it, or private and
 * draft ones the user's TM API token gives access to (never put in the index) - are candidates when
 * their centre is within {@link #CENTRE_MARGIN_DEG} of the area instead.
 */
final class TmProjectSearch {

    static final String TM_API = "https://tasking-manager-production-api.hotosm.org/api/v2";
    static final String TM_PROJECT_URL = "https://tasks.hotosm.org/projects/";
    private static final String INDEX_RESOURCE = "/data/betterworkspace/tm-aoi-index.csv";

    /** How close (degrees of latitude, ~220 km) a project that isn't in the index must be centred to the search area. */
    static final double CENTRE_MARGIN_DEG = 2.0;
    /** After this many projects in a row couldn't be fetched, TM is treated as down and the search stops. */
    private static final int MAX_FAILURES_IN_A_ROW = 3;
    /** Above this many projects to check (a few minutes' worth), the user is asked before the search goes on. */
    static final int ASK_ABOVE = 200;
    /** Above this many projects to check, the search refuses: too many requests to TM for one search. */
    static final int MAX_CANDIDATES = 1500;
    /** How long TM's project list (~2 MB) is reused, so searching again doesn't download it again. */
    private static final long LIST_REUSE_MS = 15 * 60_000L;

    /** Columns of the CSV export, in this order. The layer's features are tagged with these too, except {@link #CSV_ONLY}. */
    static final List<String> COLUMNS = List.of("project_id", "name", "status", "private", "priority",
            "difficulty", "organisation", "campaigns", "author", "created", "last_updated",
            "percent_mapped", "percent_validated", "percent_bad_imagery", "mapping_types", "country_tag",
            "database", "changeset_comment", "aoi_km2", "overlap_km2", "overlap_pct", "fully_inside", "tm_url");

    /** {@link #COLUMNS} that are only in the CSV export, not tags on the layer - kept out to keep the layer's tag list short. */
    static final Set<String> CSV_ONLY = Set.of("priority", "difficulty", "country_tag",
            "aoi_km2", "overlap_km2", "overlap_pct", "fully_inside");

    /** Mean Earth radius in meters, and meters per degree of latitude on that sphere (for the overlap test's local frame). */
    private static final double EARTH_RADIUS = 6_371_008.8;
    private static final double METERS_PER_DEGREE = EARTH_RADIUS * Math.PI / 180;
    /** WGS84 semi-major axis and eccentricity, for measuring areas on the ellipsoid - see {@link #sinusoidal}. */
    private static final double WGS84_A = 6_378_137.0;
    private static final double WGS84_E = Math.sqrt(0.00669437999014);
    private static final double Q_POLE = q(Math.PI / 2);
    /** Radius of the sphere with the same surface area as the WGS84 ellipsoid (~6,371,007 m). */
    private static final double AUTHALIC_RADIUS = WGS84_A * Math.sqrt(Q_POLE / 2);
    /** Longest edge, in degrees, used as-is when measuring areas - longer ones are split, see {@link #areaKm2}. */
    private static final double MAX_EDGE_DEG = 0.05;

    private TmProjectSearch() {
    }

    /** Called with the number of projects checked so far and how many there are to check. */
    interface Progress {
        void update(int done, int total);
    }

    /** One project that overlaps the search area: its AOI (GeoJSON geometry) and its {@link #COLUMNS} values. */
    record ProjectResult(int id, JsonObject geometry, Map<String, String> properties) {
    }

    /** Everything one search found, plus what the results dialog needs to explain it. */
    static final class Result {
        final List<ProjectResult> projects = new ArrayList<>();
        /** Projects that couldn't be checked because TM kept failing - reported so the list isn't silently incomplete. */
        final List<Integer> failed = new ArrayList<>();
        /** Candidates left unchecked because the search stopped early, TM being down or asking us to slow down. */
        int notChecked;
        boolean tokenUsed;
        boolean tokenRejected;
        boolean cancelled;
        int listed;
        int candidates;
        int centreCandidates;
    }

    // =====================================================================
    //  The search
    // =====================================================================

    /** The search would have to check more than {@link #MAX_CANDIDATES} projects. */
    static final class AreaTooBigException extends IOException {
        private static final long serialVersionUID = 1L;
        final int candidates;

        AreaTooBigException(int candidates) {
            super(candidates + " HOT TM projects to check, more than " + MAX_CANDIDATES);
            this.candidates = candidates;
        }
    }

    /**
     * Finds every published or archived project whose AOI overlaps {@code area}. Requests go one at a
     * time, and the search stops early if TM keeps failing or asks to slow down. {@code authHeader}
     * (the user's TM API token, or null) adds private projects they can access and draft projects
     * they manage - see {@link #fetchProjectList}. With more than
     * {@link #ASK_ABOVE} projects to check, {@code confirmLarge} is asked first (false cancels); with
     * more than {@link #MAX_CANDIDATES}, it throws {@link AreaTooBigException}.
     */
    static Result search(SearchArea area, String authHeader, BooleanSupplier cancelled, Progress progress,
            IntPredicate confirmLarge) throws IOException {
        return search(TM_API, area, authHeader, cancelled, progress, confirmLarge);
    }

    /** {@link #search(SearchArea, String, BooleanSupplier, Progress, IntPredicate)} against the TM API at {@code api} (tests use a fake one). */
    static Result search(String api, SearchArea area, String authHeader, BooleanSupplier cancelled, Progress progress,
            IntPredicate confirmLarge) throws IOException {
        Result result = new Result();
        Fetcher tm = new Fetcher(authHeader, cancelled);
        List<double[]> listed = projectList(tm, api, authHeader); // {id, lon, lat}
        result.listed = listed.size();

        Index index = Index.get();
        double latMargin = CENTRE_MARGIN_DEG;
        double farthestLat = Math.min(80, Math.max(Math.abs(area.minLat), Math.abs(area.maxLat)) + latMargin);
        double lonMargin = Math.min(10, CENTRE_MARGIN_DEG / Math.cos(Math.toRadians(farthestLat)));
        List<Integer> candidates = new ArrayList<>();
        for (double[] p : listed) {
            int id = (int) p[0];
            double[] box = index.box(id);
            if (box != null) {
                if (area.touches(box)) {
                    candidates.add(id);
                }
            } else if (p[1] >= area.minLon - lonMargin && p[1] <= area.maxLon + lonMargin
                    && p[2] >= area.minLat - latMargin && p[2] <= area.maxLat + latMargin) {
                candidates.add(id);
                result.centreCandidates++;
            }
        }
        Collections.sort(candidates);
        result.candidates = candidates.size();
        if (candidates.size() > MAX_CANDIDATES) {
            throw new AreaTooBigException(candidates.size());
        }
        if (candidates.size() > ASK_ABOVE && !confirmLarge.test(candidates.size())) {
            result.cancelled = true;
            return result;
        }
        progress.update(0, candidates.size());

        int failedInARow = 0;
        for (int i = 0; i < candidates.size(); i++) {
            if (cancelled.getAsBoolean()) {
                result.cancelled = true;
                return result;
            }
            int id = candidates.get(i);
            try {
                JsonObject aoi = tm.getJson(api + "/projects/" + id + "/queries/aoi/?as_file=false");
                Overlap overlap = aoi == null ? null : area.overlap(aoi);
                if (overlap != null) {
                    JsonObject summary = tm.getJson(api + "/projects/" + id + "/queries/summary/");
                    if (summary == null) {
                        result.failed.add(id);
                    } else {
                        result.projects.add(new ProjectResult(id, geometryOf(aoi), properties(id, summary, overlap)));
                    }
                }
                failedInARow = 0;
            } catch (IOException e) {
                Logging.warn("BetterWorkspace: could not check HOT TM project #" + id + ": " + e);
                result.failed.add(id);
                if (e instanceof TmBusyException || ++failedInARow >= MAX_FAILURES_IN_A_ROW) {
                    // TM is down or asking us to slow down - stop here rather than keep knocking.
                    result.notChecked = candidates.size() - i - 1;
                    break;
                }
            } catch (RuntimeException e) {
                // Unexpected data for this one project, not TM failing.
                Logging.warn("BetterWorkspace: could not check HOT TM project #" + id + ": " + e);
                result.failed.add(id);
            }
            progress.update(i + 1, candidates.size());
        }
        result.tokenUsed = authHeader != null && !tm.tokenRejected;
        result.tokenRejected = tm.tokenRejected;
        Logging.info("BetterWorkspace: Find HOT TM projects - {0} projects listed, index of {1} (updated {2}), "
                + "{3} candidates ({4} by centre), {5} overlap, {6} failed, {7} not checked", result.listed,
                index.size(), index.updated, result.candidates, result.centreCandidates, result.projects.size(),
                result.failed.size(), result.notChecked);
        return result;
    }

    /** TM's project list as last downloaded, see {@link #projectList}. */
    private record CachedList(String key, long downloadedAt, List<double[]> projects, boolean tokenRejected) {
    }

    private static CachedList cachedList;

    /**
     * {@link #fetchProjectList}, reused for {@link #LIST_REUSE_MS} with the same token, so searching
     * several areas in a row downloads it once. A token TM rejected stays rejected for that time too.
     */
    private static List<double[]> projectList(Fetcher tm, String api, String authHeader) throws IOException {
        String key = api + '\n' + authHeader;
        synchronized (TmProjectSearch.class) {
            CachedList cached = cachedList;
            if (cached != null && cached.key().equals(key)
                    && System.currentTimeMillis() - cached.downloadedAt() < LIST_REUSE_MS) {
                if (cached.tokenRejected()) {
                    tm.dropToken();
                }
                return cached.projects();
            }
        }
        List<double[]> projects = Collections.unmodifiableList(fetchProjectList(tm, api, authHeader != null));
        synchronized (TmProjectSearch.class) {
            cachedList = new CachedList(key, System.currentTimeMillis(), projects, tm.tokenRejected);
        }
        return projects;
    }

    /**
     * Every published or archived project TM lists, as {id, centre lon, centre lat} - plus, with a
     * token ({@code withDrafts}), draft projects. TM itself decides which drafts: only those the
     * token's user manages (their organisation's, or ones their team is project manager of; every
     * draft for a TM admin). Without a token TM never lists drafts, so they aren't asked for.
     */
    private static List<double[]> fetchProjectList(Fetcher tm, String api, boolean withDrafts) throws IOException {
        JsonObject root = tm.getJson(api + "/projects/?projectStatuses=PUBLISHED,ARCHIVED" + (withDrafts ? ",DRAFT" : "")
                + "&action=any&omitMapResults=false");
        if (root == null) {
            throw new IOException("TM's project list wasn't found (HTTP 404)");
        }
        List<double[]> projects = new ArrayList<>();
        for (JsonValue v : root.getJsonObject("mapResults").getJsonArray("features")) {
            JsonObject feature = v.asJsonObject();
            JsonArray c = feature.getJsonObject("geometry").getJsonArray("coordinates");
            double lon = c.getJsonNumber(0).doubleValue();
            projects.add(new double[] {feature.getJsonObject("properties").getInt("projectId"),
                    lon + wrapShift(lon), c.getJsonNumber(1).doubleValue()});
        }
        return projects;
    }

    // =====================================================================
    //  TM requests
    // =====================================================================

    /** TM asked us to slow down (HTTP 429) for longer than is worth waiting, or kept asking: the search stops. */
    static final class TmBusyException extends IOException {
        private static final long serialVersionUID = 1L;

        TmBusyException(String message) {
            super(message);
        }
    }

    /**
     * GETs JSON from TM with the user's token if there is one: one request at a time, at most 2 a
     * second, retrying briefly when TM is busy or failing.
     */
    private static final class Fetcher {
        /** Waits before the 1st and 2nd retry of a request TM answered with 429 or 5xx, or not at all. */
        private static final long[] RETRY_WAIT_MS = {2000, 5000};
        /** Gap between the starts of two requests, even when TM answers faster. */
        private static final long MIN_REQUEST_SPACING_MS = 500;
        /** The longest wait TM may ask for with Retry-After (HTTP 429) before the search gives up instead. */
        private static final long MAX_RETRY_AFTER_MS = 60_000;
        private String authHeader;
        private final BooleanSupplier cancelled;
        private long lastRequestAt;
        boolean tokenRejected;

        Fetcher(String authHeader, BooleanSupplier cancelled) {
            this.authHeader = authHeader;
            this.cancelled = cancelled;
        }

        /** The response as JSON, or null if TM says it doesn't exist (404). */
        JsonObject getJson(String url) throws IOException {
            int retries = 0;
            while (true) {
                pause(lastRequestAt + MIN_REQUEST_SPACING_MS - System.currentTimeMillis());
                lastRequestAt = System.currentTimeMillis();
                HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", BetterWorkspacePlugin.userAgent());
                if (authHeader != null) {
                    conn.setRequestProperty("Authorization", authHeader);
                }
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                int code;
                String retryAfter;
                try {
                    code = conn.getResponseCode();
                    if (code == 200) {
                        try (InputStream in = conn.getInputStream(); JsonReader reader = Json.createReader(in)) {
                            return reader.readObject();
                        }
                    }
                    retryAfter = conn.getHeaderField("Retry-After");
                } catch (IOException e) {
                    if (retries < RETRY_WAIT_MS.length) {
                        pause(RETRY_WAIT_MS[retries++]);
                        continue;
                    }
                    throw e;
                } finally {
                    conn.disconnect();
                }
                if (code == 401 && authHeader != null) {
                    // An expired or mistyped token - carry on without it (public projects only) and say so.
                    Logging.warn("BetterWorkspace: TM rejected the HOT TM API token, searching without it");
                    dropToken();
                    continue;
                }
                if (code == 404) {
                    return null;
                }
                if (code == 429) {
                    // TM asking us to slow down: wait as long as it says, within reason - otherwise stop knocking.
                    long wait = retries < RETRY_WAIT_MS.length
                            ? Math.max(RETRY_WAIT_MS[retries], 1000 * seconds(retryAfter)) : Long.MAX_VALUE;
                    if (wait > MAX_RETRY_AFTER_MS) {
                        throw new TmBusyException("TM asked to slow down (HTTP 429"
                                + (retryAfter == null ? "" : ", Retry-After: " + retryAfter) + ")");
                    }
                    retries++;
                    pause(wait);
                    continue;
                }
                if (code >= 500 && retries < RETRY_WAIT_MS.length) {
                    pause(RETRY_WAIT_MS[retries++]);
                    continue;
                }
                throw new IOException("TM API returned HTTP " + code);
            }
        }

        /** Goes on without the token TM rejected, public projects only. */
        void dropToken() {
            authHeader = null;
            tokenRejected = true;
        }

        /** A Retry-After value in seconds (0 if missing or given as a date). */
        private static long seconds(String retryAfter) {
            try {
                return retryAfter == null ? 0 : Math.max(0, Long.parseLong(retryAfter.trim()));
            } catch (NumberFormatException e) {
                return 0;
            }
        }

        /** Waits {@code ms} (if positive), giving up as soon as the user cancels. */
        private void pause(long ms) throws IOException {
            long until = System.currentTimeMillis() + ms;
            do {
                if (cancelled.getAsBoolean()) {
                    throw new IOException("cancelled");
                }
                long left = until - System.currentTimeMillis();
                if (left <= 0) {
                    return;
                }
                try {
                    Thread.sleep(Math.min(left, 250));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
            } while (true);
        }
    }

    // =====================================================================
    //  Bundled index of public projects' bounding boxes
    // =====================================================================

    /** Project ID to {min lon, min lat, max lon, max lat}, read once from the jar. */
    private static final class Index {
        private static Index instance;
        private final Map<Integer, double[]> boxes;
        final String updated;

        private Index(Map<Integer, double[]> boxes, String updated) {
            this.boxes = boxes;
            this.updated = updated;
        }

        static synchronized Index get() {
            if (instance == null) {
                instance = load();
            }
            return instance;
        }

        double[] box(int id) {
            return boxes.get(id);
        }

        int size() {
            return boxes.size();
        }

        private static Index load() {
            Map<Integer, double[]> boxes = new HashMap<>();
            String updated = "?";
            try (InputStream in = TmProjectSearch.class.getResourceAsStream(INDEX_RESOURCE)) {
                if (in == null) {
                    Logging.warn("BetterWorkspace: " + INDEX_RESOURCE + " is missing from the plugin - "
                            + "every HOT TM project will be checked by its centre point instead");
                    return new Index(boxes, updated);
                }
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("#")) {
                        int at = line.indexOf("updated=");
                        if (at >= 0) {
                            updated = line.substring(at + 8).split("\\s")[0];
                        }
                    } else if (!line.isEmpty()) {
                        String[] f = line.split(",");
                        double minLon = Double.parseDouble(f[1]);
                        double maxLon = Double.parseDouble(f[3]);
                        double shift = wrapShift((minLon + maxLon) / 2);
                        boxes.put(Integer.parseInt(f[0]), new double[] {minLon + shift,
                                Double.parseDouble(f[2]), maxLon + shift, Double.parseDouble(f[4])});
                    }
                }
            } catch (IOException | RuntimeException e) {
                Logging.warn("BetterWorkspace: could not read the bundled HOT TM project index: " + e);
            }
            return new Index(boxes, updated);
        }
    }

    // =====================================================================
    //  Geometry
    // =====================================================================

    /** Overlap between one project's AOI and the search area, in km². */
    record Overlap(double aoiKm2, double overlapKm2) {
        /** Share of the project's AOI that lies inside the search area. */
        double percent() {
            return aoiKm2 > 0 ? 100 * overlapKm2 / aoiKm2 : 0;
        }

        /** At least 99.99% inside - exact boundary matches leave floating-point slivers. */
        boolean fullyInside() {
            return aoiKm2 - overlapKm2 <= aoiKm2 * 1e-4;
        }
    }

    /**
     * The area to search in, as a {@link java.awt.geom.Area} in a local metric frame: a plain scaling
     * of longitude/latitude around the area's centre. Being linear, it keeps edges straight exactly as
     * TM's database (and GeoJSON) treats them, so overlap tests aren't distorted however big a project
     * is. Sizes in km² are measured separately in an equal-area projection, see {@link #areaKm2}.
     */
    static final class SearchArea {
        final double minLon;
        final double minLat;
        final double maxLon;
        final double maxLat;
        private final double lon0;
        private final double lat0;
        private final double kx;
        private final double ky;
        private final Area area;

        private SearchArea(List<List<List<double[]>>> polygons, double[] box) {
            minLon = box[0];
            minLat = box[1];
            maxLon = box[2];
            maxLat = box[3];
            lon0 = (minLon + maxLon) / 2;
            lat0 = (minLat + maxLat) / 2;
            ky = METERS_PER_DEGREE;
            kx = METERS_PER_DEGREE * Math.max(Math.cos(Math.toRadians(lat0)), 1e-6);
            area = new Area();
            // One Area per selected object (its rings combined even-odd, so holes stay holes), then the
            // union of them all - so selecting several areas searches all of them.
            for (List<List<double[]>> polygon : polygons) {
                area.add(new Area(toPath(polygon)));
            }
        }

        /**
         * A search area from polygons in longitude/latitude: each polygon is a list of rings (outer
         * and holes, any order or orientation), each ring a list of {lon, lat}. Null if there's nothing.
         */
        static SearchArea of(List<List<List<double[]>>> polygons) {
            double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
            for (List<List<double[]>> polygon : polygons) {
                for (List<double[]> ring : polygon) {
                    for (double[] p : ring) {
                        grow(box, p);
                    }
                }
            }
            if (box[0] > box[2]) {
                return null;
            }
            SearchArea searchArea = new SearchArea(polygons, box);
            return searchArea.area.isEmpty() ? null : searchArea;
        }

        double areaKm2() {
            return TmProjectSearch.areaKm2(area, this);
        }

        /**
         * Whether a box {min lon, min lat, max lon, max lat} overlaps the area itself, not just its
         * bounding box - so an irregular or diagonal area doesn't fetch every project around it.
         * Exact, as the box's edges stay straight in this frame.
         */
        boolean touches(double[] box) {
            if (box[0] > maxLon || box[2] < minLon || box[1] > maxLat || box[3] < minLat) {
                return false;
            }
            double x0 = (box[0] - lon0) * kx;
            double y0 = (box[1] - lat0) * ky;
            // A box of zero width or height (never seen, but cheap to allow for) still gets checked.
            return area.intersects(x0, y0, Math.max((box[2] - lon0) * kx - x0, 1e-3),
                    Math.max((box[3] - lat0) * ky - y0, 1e-3));
        }

        /** How a project's AOI (a GeoJSON geometry or feature) overlaps this area, or null if it doesn't. */
        Overlap overlap(JsonObject aoiGeoJson) {
            List<List<List<double[]>>> polygons = new ArrayList<>();
            collectPolygons(aoiGeoJson, polygons);
            double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
            Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
            for (List<List<double[]>> polygon : polygons) {
                for (List<double[]> ring : polygon) {
                    for (double[] p : ring) {
                        grow(box, p);
                    }
                    addRing(path, ring);
                }
            }
            if (box[0] > maxLon || box[2] < minLon || box[1] > maxLat || box[3] < minLat) {
                return null; // boxes don't even touch
            }
            // All rings in one even-odd path: holes and separate parts both come out right for any
            // valid (non-self-overlapping) multipolygon, and it's much faster than one Area per part.
            Area aoi = new Area(path);
            Area common = new Area(aoi);
            common.intersect(area);
            if (common.isEmpty()) {
                return null;
            }
            double overlapKm2 = TmProjectSearch.areaKm2(common, this);
            return overlapKm2 > 0 ? new Overlap(TmProjectSearch.areaKm2(aoi, this), overlapKm2) : null;
        }

        private Path2D toPath(List<List<double[]>> rings) {
            Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
            for (List<double[]> ring : rings) {
                addRing(path, ring);
            }
            return path;
        }

        private void addRing(Path2D path, List<double[]> ring) {
            if (ring.size() < 3) {
                return;
            }
            boolean first = true;
            for (double[] p : ring) {
                double x = (p[0] - lon0) * kx;
                double y = (p[1] - lat0) * ky;
                if (first) {
                    path.moveTo(x, y);
                    first = false;
                } else {
                    path.lineTo(x, y);
                }
            }
            path.closePath();
        }

        double lon(double x) {
            return x / kx + lon0;
        }

        double lat(double y) {
            return y / ky + lat0;
        }

        private static void grow(double[] box, double[] p) {
            box[0] = Math.min(box[0], p[0]);
            box[1] = Math.min(box[1], p[1]);
            box[2] = Math.max(box[2], p[0]);
            box[3] = Math.max(box[3], p[1]);
        }
    }

    /**
     * Area in km² of a shape in {@code frame}'s local coordinates, measured in an equal-area
     * (sinusoidal) projection centred on the frame. Edges longer than {@link #MAX_EDGE_DEG} are split
     * first, so even a project the size of a country is measured accurately.
     */
    static double areaKm2(Area shape, SearchArea frame) {
        double twiceArea = 0;
        double[] seg = new double[6];
        List<double[]> ring = new ArrayList<>();
        for (PathIterator it = shape.getPathIterator(null); !it.isDone(); it.next()) {
            int type = it.currentSegment(seg);
            if (type == PathIterator.SEG_MOVETO) {
                twiceArea += ringTwiceArea(ring, frame.lon0);
                ring.clear();
                ring.add(new double[] {frame.lon(seg[0]), frame.lat(seg[1])});
            } else if (type == PathIterator.SEG_LINETO) {
                ring.add(new double[] {frame.lon(seg[0]), frame.lat(seg[1])});
            } else if (type == PathIterator.SEG_CLOSE) {
                twiceArea += ringTwiceArea(ring, frame.lon0);
                ring.clear();
            }
        }
        twiceArea += ringTwiceArea(ring, frame.lon0);
        // java.awt.geom.Area traces holes the opposite way round to outer rings, so their signed
        // areas cancel out of the total as they should.
        return Math.abs(twiceArea) / 2 / 1e6;
    }

    /**
     * Twice the signed area (m²) of one ring of {lon, lat} points - positive if it runs counter-clockwise -
     * in a sinusoidal projection with central meridian {@code lon0}. Also used by {@link AreaSplitter}.
     */
    static double ringTwiceArea(List<double[]> ring, double lon0) {
        if (ring.size() < 3) {
            return 0;
        }
        double sum = 0;
        double[] prev = sinusoidal(ring.get(ring.size() - 1), lon0);
        double[] prevLonLat = ring.get(ring.size() - 1);
        for (double[] lonLat : ring) {
            int steps = (int) Math.ceil(Math.max(Math.abs(lonLat[0] - prevLonLat[0]), Math.abs(lonLat[1] - prevLonLat[1])) / MAX_EDGE_DEG);
            for (int s = 1; s <= Math.max(steps, 1); s++) {
                double t = (double) s / Math.max(steps, 1);
                double[] p = sinusoidal(new double[] {prevLonLat[0] + t * (lonLat[0] - prevLonLat[0]),
                        prevLonLat[1] + t * (lonLat[1] - prevLonLat[1])}, lon0);
                sum += prev[0] * p[1] - p[0] * prev[1];
                prev = p;
            }
            prevLonLat = lonLat;
        }
        return sum;
    }

    /**
     * Sinusoidal projection of the WGS84 ellipsoid via its authalic (equal-area) sphere: latitudes
     * are moved to where they'd be on a sphere of the same surface area, so areas come out as GIS
     * tools measure them on the ellipsoid (a plain sphere is up to ~0.5% off).
     */
    private static double[] sinusoidal(double[] lonLat, double lon0) {
        double beta = Math.asin(Math.max(-1, Math.min(1, q(Math.toRadians(lonLat[1])) / Q_POLE)));
        return new double[] {AUTHALIC_RADIUS * Math.toRadians(lonLat[0] - lon0) * Math.cos(beta), AUTHALIC_RADIUS * beta};
    }

    /** The "q" function of the authalic latitude (Snyder, Map Projections - A Working Manual, eq. 3-12). */
    private static double q(double phi) {
        double s = Math.sin(phi);
        double es = WGS84_E * s;
        return (1 - WGS84_E * WGS84_E) * (s / (1 - es * es) - Math.log((1 - es) / (1 + es)) / (2 * WGS84_E));
    }

    // =====================================================================
    //  GeoJSON
    // =====================================================================

    /** Adds every polygon (a list of rings, each a list of {lon, lat}) in a GeoJSON geometry, feature or collection. */
    static void collectPolygons(JsonValue value, List<List<List<double[]>>> out) {
        if (!(value instanceof JsonObject o)) {
            return;
        }
        switch (o.getString("type", "")) {
            case "Polygon" -> out.add(rings(o.getJsonArray("coordinates")));
            case "MultiPolygon" -> {
                for (JsonValue polygon : o.getJsonArray("coordinates")) {
                    out.add(rings(polygon.asJsonArray()));
                }
            }
            case "GeometryCollection" -> {
                for (JsonValue g : o.getJsonArray("geometries")) {
                    collectPolygons(g, out);
                }
            }
            case "Feature" -> collectPolygons(o.get("geometry"), out);
            case "FeatureCollection" -> {
                for (JsonValue f : o.getJsonArray("features")) {
                    collectPolygons(f, out);
                }
            }
            default -> {
                // points and lines have no area to overlap with
            }
        }
    }

    /** One GeoJSON polygon's rings, shifted to within -180..180 if it was drawn beyond (see {@link #wrapShift}). */
    private static List<List<double[]>> rings(JsonArray polygon) {
        List<List<double[]>> rings = new ArrayList<>();
        double minLon = Double.POSITIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;
        for (JsonValue ring : polygon) {
            List<double[]> points = new ArrayList<>();
            for (JsonValue position : ring.asJsonArray()) {
                JsonArray p = position.asJsonArray();
                double lon = p.getJsonNumber(0).doubleValue();
                minLon = Math.min(minLon, lon);
                maxLon = Math.max(maxLon, lon);
                points.add(new double[] {lon, p.getJsonNumber(1).doubleValue()});
            }
            rings.add(points);
        }
        double shift = minLon <= maxLon ? wrapShift((minLon + maxLon) / 2) : 0;
        if (shift != 0) {
            for (List<double[]> ring : rings) {
                for (double[] p : ring) {
                    p[0] += shift;
                }
            }
        }
        return rings;
    }

    /**
     * How far to shift longitudes centred on {@code lon} so they land within -180..180: a few TM
     * outlines were drawn on a map scrolled round the world (e.g. #7378, in Sri Lanka, at 440 degrees
     * east). Polygons that only cross the antimeridian a little stay as they are.
     */
    static double wrapShift(double lon) {
        return -360.0 * Math.round(lon / 360);
    }

    /** The geometry itself, whether TM sent a bare geometry or a feature. */
    private static JsonObject geometryOf(JsonObject aoi) {
        return "Feature".equals(aoi.getString("type", "")) ? aoi.getJsonObject("geometry") : aoi;
    }

    // =====================================================================
    //  Layer data
    // =====================================================================

    /**
     * The results as layer data: one object per project, tagged with its {@link #COLUMNS} except
     * {@link #CSV_ONLY} (empty ones left out). An AOI with one ring becomes a closed way; one with several parts or holes becomes a
     * single multipolygon relation. Built here rather than with JOSM's GeoJSON reader, which tags every
     * part of a multi-part AOI separately and joins the nodes of neighbouring AOIs.
     */
    static DataSet toDataSet(List<ProjectResult> projects) {
        DataSet data = new DataSet();
        for (ProjectResult project : projects) {
            List<List<List<double[]>>> polygons = new ArrayList<>();
            collectPolygons(project.geometry(), polygons);
            List<RelationMember> members = new ArrayList<>();
            for (List<List<double[]>> polygon : polygons) {
                Way outer = polygon.isEmpty() ? null : ring(data, polygon.get(0));
                if (outer == null) {
                    continue; // a degenerate part - nothing to draw
                }
                members.add(new RelationMember("outer", outer));
                for (List<double[]> hole : polygon.subList(1, polygon.size())) {
                    Way inner = ring(data, hole);
                    if (inner != null) {
                        members.add(new RelationMember("inner", inner));
                    }
                }
            }
            Map<String, String> tags = new LinkedHashMap<>();
            project.properties().forEach((key, value) -> {
                if (!value.isEmpty() && !CSV_ONLY.contains(key)) {
                    tags.put(key, value);
                }
            });
            if (members.size() == 1) {
                members.get(0).getWay().setKeys(tags);
            } else if (!members.isEmpty()) {
                tags.put("type", "multipolygon");
                Relation multipolygon = new Relation();
                multipolygon.setKeys(tags);
                multipolygon.setMembers(members);
                data.addPrimitive(multipolygon);
            }
        }
        return data;
    }

    /** Adds a ring's nodes and its closed way to {@code data}; null if it has fewer than 3 distinct points. */
    private static Way ring(DataSet data, List<double[]> points) {
        int end = points.size();
        while (end > 1 && Arrays.equals(points.get(0), points.get(end - 1))) {
            end--; // GeoJSON repeats the first point at the end - the way closes on the first node instead
        }
        List<Node> nodes = new ArrayList<>();
        double[] previous = null;
        for (double[] p : points.subList(0, end)) {
            if (!Arrays.equals(p, previous)) {
                nodes.add(new Node(new LatLon(p[1], p[0])));
                previous = p;
            }
        }
        if (nodes.size() < 3) {
            return null;
        }
        nodes.forEach(data::addPrimitive);
        nodes.add(nodes.get(0));
        Way way = new Way();
        way.setNodes(nodes);
        data.addPrimitive(way);
        return way;
    }

    // =====================================================================
    //  Attributes and CSV
    // =====================================================================

    private static Map<String, String> properties(int id, JsonObject summary, Overlap overlap) {
        Map<String, String> p = new LinkedHashMap<>();
        JsonValue info = summary.get("projectInfo");
        String name = info instanceof JsonObject infoObject ? text(infoObject, "name") : "";
        p.put("project_id", String.valueOf(id));
        p.put("name", name.isEmpty() ? text(summary, "name") : name);
        p.put("status", text(summary, "status"));
        JsonValue isPrivate = summary.get("private");
        JsonValue.ValueType privateType = isPrivate == null ? JsonValue.ValueType.NULL : isPrivate.getValueType();
        p.put("private", privateType == JsonValue.ValueType.TRUE ? "yes" : privateType == JsonValue.ValueType.FALSE ? "no" : "");
        p.put("priority", text(summary, "projectPriority"));
        p.put("difficulty", text(summary, "difficulty"));
        p.put("organisation", text(summary, "organisationName"));
        p.put("campaigns", join(summary, "campaigns"));
        p.put("author", text(summary, "author"));
        p.put("created", date(text(summary, "created")));
        p.put("last_updated", date(text(summary, "lastUpdated")));
        p.put("percent_mapped", text(summary, "percentMapped"));
        p.put("percent_validated", text(summary, "percentValidated"));
        p.put("percent_bad_imagery", text(summary, "percentBadImagery"));
        p.put("mapping_types", join(summary, "mappingTypes"));
        p.put("country_tag", join(summary, "countryTag"));
        p.put("database", text(summary, "database"));
        p.put("changeset_comment", text(summary, "changesetComment"));
        p.put("aoi_km2", String.format(Locale.ROOT, "%.3f", overlap.aoiKm2()));
        p.put("overlap_km2", String.format(Locale.ROOT, "%.3f", overlap.overlapKm2()));
        p.put("overlap_pct", String.format(Locale.ROOT, "%.1f", overlap.percent()));
        p.put("fully_inside", overlap.fullyInside() ? "yes" : "no");
        p.put("tm_url", TM_PROJECT_URL + id);
        return p;
    }

    /** A value as one line of text ("" when missing or null): line breaks become spaces, ends are trimmed. */
    private static String text(JsonObject o, String key) {
        JsonValue v = o.get(key);
        String s;
        if (v == null || v == JsonValue.NULL) {
            s = "";
        } else if (v instanceof JsonString str) {
            s = str.getString();
        } else if (v instanceof JsonNumber num) {
            s = num.toString();
        } else {
            s = v.toString();
        }
        return s.replaceAll("\\s*[\\r\\n]+\\s*", " ").trim();
    }

    /** A JSON array of strings, or of objects with a "name" (campaigns), joined with "; ". */
    private static String join(JsonObject o, String key) {
        JsonValue v = o.get(key);
        if (!(v instanceof JsonArray array)) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (JsonValue item : array) {
            if (item instanceof JsonString s) {
                parts.add(s.getString().trim());
            } else if (item instanceof JsonObject obj) {
                parts.add(text(obj, "name"));
            }
        }
        parts.removeIf(String::isEmpty);
        return String.join("; ", parts);
    }

    private static String date(String timestamp) {
        return timestamp.length() >= 10 ? timestamp.substring(0, 10) : timestamp;
    }

    /** UTF-8 with a byte-order mark (so Excel shows accents right), CRLF line ends, quoted where needed. */
    static void writeCsv(Path file, List<ProjectResult> projects) throws IOException {
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write('﻿'); // byte-order mark
            w.write(String.join(",", COLUMNS));
            w.write("\r\n");
            for (ProjectResult r : projects) {
                List<String> cells = new ArrayList<>();
                for (String column : COLUMNS) {
                    cells.add(csvCell(r.properties().getOrDefault(column, "")));
                }
                w.write(String.join(",", cells));
                w.write("\r\n");
            }
        }
    }

    private static String csvCell(String value) {
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
