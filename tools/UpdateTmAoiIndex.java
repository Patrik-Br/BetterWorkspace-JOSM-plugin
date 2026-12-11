import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;

/**
 * Builds and updates {@code data/betterworkspace/tm-aoi-index.csv}: the bounding box of every public
 * PUBLISHED or ARCHIVED HOT Tasking Manager project. The plugin's "Find HOT TM projects" ships this
 * file, so a search only has to fetch the outlines of projects whose box touches the selected area -
 * the TM API itself has no public "projects in this area" query.
 *
 * <p>Usage, from the repo root (lib/josm-tested.jar provides the JSON library):
 * <pre>
 *   java -cp lib/josm-tested.jar tools/UpdateTmAoiIndex.java data/betterworkspace/tm-aoi-index.csv [--limit N]
 * </pre>
 * or simply {@code update-tm-index.bat} / {@code update-tm-index.sh}. Not part of the plugin build.
 *
 * <ul>
 * <li>Anonymous on purpose: it never sends a TM API token, so private and draft projects can't end up in
 *     the index - TM lists those only to signed-in users allowed to see them, and this asks only for
 *     PUBLISHED and ARCHIVED anyway. A project that goes back to draft or private is dropped on the next run.</li>
 * <li>Incremental: a project's outline can't be changed once it's created, so only projects missing from
 *     the index are fetched, and projects that are no longer public are dropped. The same command builds
 *     the index from scratch, resumes an interrupted run, and adds new projects before a release.</li>
 * <li>Gentle on the TM API: one request at a time, at most ~3 per second; waits on HTTP 429 (honouring
 *     Retry-After) and backs off on server errors; stops if 5 projects in a row fail; saves progress
 *     every 250 projects.</li>
 * </ul>
 */
public class UpdateTmAoiIndex {

    static final String API = "https://tasking-manager-production-api.hotosm.org/api/v2";
    static final String USER_AGENT = "BetterWorkspace-JOSMPlugin-IndexBuilder";
    static final long MIN_REQUEST_SPACING_MS = 350;
    static final int SAVE_EVERY = 250;
    static final int MAX_CONSECUTIVE_FAILURES = 5;
    static final long[] SERVER_ERROR_BACKOFF_SECONDS = {10, 30, 90};
    static final int MAX_RATE_LIMIT_WAITS = 5;
    static final long DEFAULT_RATE_LIMIT_WAIT_SECONDS = 60;

    static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    static long lastRequestStart;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: UpdateTmAoiIndex <index-file> [--limit N]");
            System.exit(2);
        }
        Path indexFile = Path.of(args[0]);
        int limit = Integer.MAX_VALUE;
        for (int i = 1; i < args.length; i++) {
            if ("--limit".equals(args[i]) && i + 1 < args.length) {
                limit = Integer.parseInt(args[++i]);
            }
        }

        Map<Integer, String> existing = readIndex(indexFile);
        System.out.println("Index file: " + indexFile.toAbsolutePath() + " (" + existing.size() + " projects)");

        System.out.println("Downloading TM's list of public published and archived projects...");
        Set<Integer> publicIds = fetchPublicProjectIds();
        System.out.println("TM lists " + publicIds.size() + " public published/archived projects.");

        // Safety net: if the list came back suspiciously short (a TM hiccup), keep every existing entry
        // rather than dropping thousands of perfectly good boxes.
        boolean prune = publicIds.size() >= existing.size() * 0.9;
        if (!prune) {
            System.out.println("WARNING: the list is much shorter than the index - not removing any entries this time.");
        }
        Map<Integer, String> index = new TreeMap<>();
        int removed = 0;
        for (Map.Entry<Integer, String> e : existing.entrySet()) {
            if (!prune || publicIds.contains(e.getKey())) {
                index.put(e.getKey(), e.getValue());
            } else {
                removed++;
            }
        }

        List<Integer> missing = new ArrayList<>();
        for (int id : publicIds) {
            if (!index.containsKey(id)) missing.add(id);
        }
        if (missing.size() > limit) {
            missing = missing.subList(0, limit);
        }
        System.out.println("Removed " + removed + " projects that are no longer public; fetching " + missing.size()
                + " missing outlines" + (limit == Integer.MAX_VALUE ? "" : " (--limit " + limit + ")") + ".");

        Instant start = Instant.now();
        int added = 0, gone = 0, failed = 0, consecutiveFailures = 0, done = 0;
        List<Integer> failedIds = new ArrayList<>();
        for (int id : missing) {
            String line = null;
            try {
                String body = fetchAoi(id);
                if (body == null) {
                    gone++;
                } else {
                    line = boxLine(id, body);
                    if (line == null) {
                        failed++;
                        failedIds.add(id);
                        System.out.println("  #" + id + ": AOI has no coordinates - skipped");
                    }
                }
                consecutiveFailures = 0;
            } catch (IOException | RuntimeException e) {
                failed++;
                failedIds.add(id);
                consecutiveFailures++;
                System.out.println("  #" + id + ": failed (" + e.getMessage() + ")");
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    System.out.println("Stopping: " + MAX_CONSECUTIVE_FAILURES + " projects in a row failed. "
                            + "Progress is saved - run the same command again later to continue.");
                    break;
                }
            }
            if (line != null) {
                index.put(id, line);
                added++;
                if (added % SAVE_EVERY == 0) {
                    writeIndex(indexFile, index);
                }
            }
            done++;
            if (done % 100 == 0) {
                long elapsed = Duration.between(start, Instant.now()).getSeconds();
                long eta = elapsed * (missing.size() - done) / done;
                System.out.printf("  %d/%d (%.1f%%) added %d, gone %d, failed %d - elapsed %s, ETA %s%n",
                        done, missing.size(), 100.0 * done / missing.size(), added, gone, failed,
                        hms(elapsed), hms(eta));
            }
        }
        writeIndex(indexFile, index);
        System.out.println("Done in " + hms(Duration.between(start, Instant.now()).getSeconds()) + ": added " + added
                + ", gone (404/403) " + gone + ", failed " + failed + (failedIds.isEmpty() ? "" : " " + failedIds)
                + ". The index now has " + index.size() + " projects.");
        if (failed > 0) {
            System.out.println("Run the same command again to retry the failed ones.");
        }
    }

    /** Project IDs from TM's search, anonymously - so only public projects. */
    static Set<Integer> fetchPublicProjectIds() throws IOException, InterruptedException {
        String body = get(API + "/projects/?projectStatuses=PUBLISHED,ARCHIVED&action=any&omitMapResults=false");
        if (body == null) {
            throw new IOException("TM's project list wasn't found (HTTP 404)");
        }
        try (JsonReader reader = Json.createReader(new StringReader(body))) {
            JsonObject root = reader.readObject();
            JsonArray features = root.getJsonObject("mapResults").getJsonArray("features");
            Set<Integer> ids = new TreeSet<>();
            for (JsonValue f : features) {
                ids.add(f.asJsonObject().getJsonObject("properties").getInt("projectId"));
            }
            int total = root.getJsonObject("pagination").getInt("total");
            if (total != ids.size()) {
                System.out.println("WARNING: TM reports " + total + " projects but listed " + ids.size());
            }
            return ids;
        }
    }

    /** The AOI GeoJSON, or null if TM says the project doesn't exist (404) or isn't public (403). */
    static String fetchAoi(int id) throws IOException, InterruptedException {
        return get(API + "/projects/" + id + "/queries/aoi/?as_file=false");
    }

    /** GET with the politeness rules from the class comment. Returns null on 404/403. */
    static String get(String url) throws IOException, InterruptedException {
        int serverErrors = 0, rateLimitWaits = 0;
        while (true) {
            long wait = lastRequestStart + MIN_REQUEST_SPACING_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastRequestStart = System.currentTimeMillis();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(180))
                    .GET()
                    .build();
            try {
                HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int code = response.statusCode();
                if (code == 200) return response.body();
                if (code == 404 || code == 403) return null;
                if (code == 429) {
                    if (++rateLimitWaits > MAX_RATE_LIMIT_WAITS) throw new IOException("HTTP 429 (rate limited) kept repeating");
                    long seconds = response.headers().firstValue("Retry-After").map(UpdateTmAoiIndex::parseSeconds)
                            .orElse(DEFAULT_RATE_LIMIT_WAIT_SECONDS);
                    System.out.println("  TM asked to slow down (HTTP 429) - waiting " + seconds + " s");
                    Thread.sleep(seconds * 1000);
                    continue;
                }
                if (code >= 500 && serverErrors < SERVER_ERROR_BACKOFF_SECONDS.length) {
                    long seconds = SERVER_ERROR_BACKOFF_SECONDS[serverErrors++];
                    System.out.println("  HTTP " + code + " - waiting " + seconds + " s before retrying");
                    Thread.sleep(seconds * 1000);
                    continue;
                }
                throw new IOException("HTTP " + code);
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("HTTP ")) throw e;
                if (serverErrors < SERVER_ERROR_BACKOFF_SECONDS.length) {
                    long seconds = SERVER_ERROR_BACKOFF_SECONDS[serverErrors++];
                    System.out.println("  " + e + " - waiting " + seconds + " s before retrying");
                    Thread.sleep(seconds * 1000);
                    continue;
                }
                throw e;
            }
        }
    }

    static long parseSeconds(String retryAfter) {
        try {
            return Math.max(1, Math.min(600, Long.parseLong(retryAfter.trim())));
        } catch (NumberFormatException e) {
            return DEFAULT_RATE_LIMIT_WAIT_SECONDS;
        }
    }

    /** {@code id,min_lon,min_lat,max_lon,max_lat}, rounded outward to 4 decimals, or null if there are no coordinates. */
    static String boxLine(int id, String aoiJson) {
        JsonValue root;
        try (JsonReader reader = Json.createReader(new StringReader(aoiJson))) {
            root = reader.readValue();
        }
        double[] box = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        collect(root, box);
        if (box[0] > box[2]) return null;
        double shift = wrapShift((box[0] + box[2]) / 2);
        return id + "," + round(box[0] + shift, RoundingMode.FLOOR) + "," + round(box[1], RoundingMode.FLOOR) + ","
                + round(box[2] + shift, RoundingMode.CEILING) + "," + round(box[3], RoundingMode.CEILING);
    }

    /**
     * How far to shift a box centred on {@code lon} so it lands within -180..180: a few TM outlines
     * were drawn on a map scrolled round the world (e.g. #7378, in Sri Lanka, at 440 degrees east).
     * The plugin does the same, see TmProjectSearch.wrapShift.
     */
    static double wrapShift(double lon) {
        return -360.0 * Math.round(lon / 360);
    }

    /** An index line with its box brought within -180..180 (see {@link #wrapShift}), unchanged if it already is. */
    static String wrapped(String line) {
        String[] f = line.split(",");
        double shift = wrapShift((Double.parseDouble(f[1]) + Double.parseDouble(f[3])) / 2);
        if (shift == 0) return line;
        BigDecimal by = BigDecimal.valueOf(shift);
        return f[0] + "," + new BigDecimal(f[1]).add(by).toPlainString() + "," + f[2] + ","
                + new BigDecimal(f[3]).add(by).toPlainString() + "," + f[4];
    }

    /** Grows {@code box} by every [lon, lat] position anywhere in a GeoJSON geometry, feature or collection. */
    static void collect(JsonValue value, double[] box) {
        if (value instanceof JsonObject o) {
            for (String key : new String[] {"coordinates", "geometry", "geometries", "features"}) {
                if (o.containsKey(key) && !o.isNull(key)) collect(o.get(key), box);
            }
        } else if (value instanceof JsonArray a && !a.isEmpty()) {
            if (a.get(0) instanceof JsonNumber && a.size() >= 2) {
                double lon = a.getJsonNumber(0).doubleValue(), lat = a.getJsonNumber(1).doubleValue();
                box[0] = Math.min(box[0], lon);
                box[1] = Math.min(box[1], lat);
                box[2] = Math.max(box[2], lon);
                box[3] = Math.max(box[3], lat);
            } else {
                for (JsonValue v : a) collect(v, box);
            }
        }
    }

    static String round(double value, RoundingMode mode) {
        return BigDecimal.valueOf(value).setScale(4, mode).toPlainString();
    }

    static Map<Integer, String> readIndex(Path file) throws IOException {
        Map<Integer, String> index = new TreeMap<>();
        if (!Files.exists(file)) return index;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            index.put(Integer.parseInt(line.substring(0, line.indexOf(','))), wrapped(line));
        }
        return index;
    }

    /** Writes via a temp file + move, so an interrupted run never leaves a half-written index. */
    static void writeIndex(Path file, Map<Integer, String> index) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# HOT Tasking Manager project AOI bounding boxes, for BetterWorkspace's \"Find HOT TM projects\".\n");
        sb.append("# Public PUBLISHED and ARCHIVED projects only. Built by tools/UpdateTmAoiIndex.java - don't edit by hand.\n");
        sb.append("# updated=").append(Instant.now().truncatedTo(ChronoUnit.SECONDS)).append(" projects=").append(index.size()).append('\n');
        sb.append("# project_id,min_lon,min_lat,max_lon,max_lat\n");
        for (String line : index.values()) {
            sb.append(line).append('\n');
        }
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, "tm-aoi-index", ".tmp");
        Files.writeString(tmp, sb, StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static String hms(long seconds) {
        return seconds >= 3600 ? (seconds / 3600) + "h" + String.format("%02dm", seconds % 3600 / 60)
                : (seconds / 60) + "m" + String.format("%02ds", seconds % 60);
    }
}
