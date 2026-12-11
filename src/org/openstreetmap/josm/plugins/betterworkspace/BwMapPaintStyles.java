package org.openstreetmap.josm.plugins.betterworkspace;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;

import org.openstreetmap.josm.data.preferences.sources.SourceEntry;
import org.openstreetmap.josm.data.preferences.sources.SourceType;
import org.openstreetmap.josm.gui.mappaint.MapPaintStyles;
import org.openstreetmap.josm.gui.mappaint.StyleSource;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * The plugin's one MapCSS map paint style, "BetterWorkspace paint style", which draws every layer the
 * plugin creates: the Esri imagery date grid and the HOT TM projects. Each has its own group of
 * style settings (colors, labels), under Map Paint Styles → right click → Style settings.
 *
 * <p>JOSM has no per-layer styling, only dataset-wide map paint styles, so every selector must only
 * ever match tags that just the plugin's own layers carry: {@code SRC_RES} (a field of Esri's
 * footprints) and {@code tm_url}.
 */
final class BwMapPaintStyles {

    static final String NAME = "BetterWorkspace paint style";
    private static final String FILE_NAME = "betterworkspace-paint-style.mapcss";
    /**
     * Bump whenever {@link #MAPCSS} changes - see {@link #ensureActive}. That includes changing one
     * of the icons it embeds (betterworkspace.svg, esri-imagery-dates.svg, tm-find-projects.svg).
     */
    private static final int VERSION = 4;
    private static final String VERSION_PREF = "betterworkspace.mapcss.styleversion";

    /**
     * Styles this one replaces, to be removed: their names, files and version preferences. Up to
     * 1.3.7 the plugin had a separate "Esri Imagery Dates" style; the others are names used while
     * 1.3.8 was being tested.
     */
    private static final List<String> OLD_NAMES = List.of("BetterWorkspace: Esri Imagery Dates",
            "BetterWorkspace: HOT TM projects", "BetterWorkspace layers");
    private static final List<String> OLD_FILE_NAMES = List.of("betterworkspace-esri-imagery-dates.mapcss",
            "betterworkspace-tm-projects.mapcss", "betterworkspace-layers.mapcss");
    private static final List<String> OLD_VERSION_PREFS =
            List.of("betterworkspace.esri.mapcss.styleversion", "betterworkspace.tmprojects.mapcss.styleversion");

    /*
     * Icons are embedded in the style as data: URLs, built from the plugin's own icons. JOSM loads
     * map paint styles at startup, BEFORE plugins, so a plugin-relative icon name (like the
     * actions' own icons use) can't be found then - and a settings group whose icon can't be found
     * is a fatal error that stops JOSM from starting. A URL to the icon online would fail the same
     * way when offline. If an icon can't be read, it's left out rather than risk that.
     *
     * Setting labels must be unique across the whole style: JOSM keys a color setting's saved value
     * by the style's title and the setting's label.
     *
     * Setting keys (setting::<key>) are chosen for the order of the Style settings menu: JOSM lists
     * a group's settings in the order of a HashMap keyed by them (16 buckets while the style has at
     * most 12 settings), and settings in the same bucket in the order they're written here. Hence
     * the uneven names. After adding, removing or renaming a setting, check the menu order again.
     */
    static final String MAPCSS =
            "meta {\n"
            + "  title: \"" + NAME + "\";\n"
            + iconLine("betterworkspace.svg")
            + "}\n"
            + "\n"
            // ---- Esri imagery dates (Load Esri Imagery Date Grid) ----
            + "settings::esri {\n"
            + "  label: tr(\"Esri imagery dates\");\n"
            + iconLine("esri-imagery-dates.svg")
            + "}\n"
            + "setting::esri_linecolor {\n"
            + "  type: color;\n"
            + "  label: tr(\"Date outline color\");\n"
            + "  default: #FF9933;\n"
            + "  group: \"esri\";\n"
            + "}\n"
            + "setting::esri_date_text_color {\n"
            + "  type: color;\n"
            + "  label: tr(\"Date text color\");\n"
            + "  default: #FFFFFF;\n"
            + "  group: \"esri\";\n"
            + "}\n"
            + "setting::esri_show_zoom {\n"
            + "  type: boolean;\n"
            + "  label: tr(\"Show zoom levels next to the date\");\n"
            + "  default: false;\n"
            + "  group: \"esri\";\n"
            + "}\n"
            + "\n"
            // ---- HOT TM projects (Find HOT TM projects) ----
            + "settings::tm {\n"
            + "  label: tr(\"HOT TM projects\");\n"
            + iconLine("tm-find-projects.svg")
            + "}\n"
            + "setting::tm_color_published {\n"
            + "  type: color;\n"
            + "  label: tr(\"Published project color\");\n"
            + "  default: #D73F3F;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_archivedcolor {\n"
            + "  type: color;\n"
            + "  label: tr(\"Archived project color\");\n"
            + "  default: #E07B26;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_draft_color {\n"
            + "  type: color;\n"
            + "  label: tr(\"Draft project color\");\n"
            + "  default: #9B59B6;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_fill {\n"
            + "  type: boolean;\n"
            + "  label: tr(\"Fill project areas\");\n"
            + "  default: true;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_text_color {\n"
            + "  type: color;\n"
            + "  label: tr(\"Label text color\");\n"
            + "  default: #FFFFFF;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_show_number {\n"
            + "  type: boolean;\n"
            + "  label: tr(\"Show project number (#id)\");\n"
            + "  default: true;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_show_name {\n"
            + "  type: boolean;\n"
            + "  label: tr(\"Show project name\");\n"
            + "  default: false;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "setting::tm_label_types {\n"
            + "  type: boolean;\n"
            + "  label: tr(\"Show mapping types\");\n"
            + "  default: false;\n"
            + "  group: \"tm\";\n"
            + "}\n"
            + "\n"
            // Esri imagery dates: matches only SRC_RES, a field unique to Esri's Citations layer.
            + "way[SRC_RES], relation[SRC_RES] {\n"
            + "  text: eval(cond(setting(\"esri_show_zoom\"), tag(\"esri_date_label\"), tag(\"date\")));\n"
            + "  font-size: 18;\n"
            + "  text-position: center;\n"
            + "  text-color: setting(\"esri_date_text_color\");\n"
            + "  text-halo-radius: 1;\n"
            + "  text-halo-color: #000000;\n"
            + "  color: setting(\"esri_linecolor\");\n"
            + "  width: 2;\n"
            + "}\n"
            + "\n"
            // HOT TM projects: matches only tm_url, a tag only Find HOT TM projects' layers carry.
            + "area[tm_url] {\n"
            + "  width: 2;\n"
            + "  color: setting(\"tm_archivedcolor\");\n"
            + "}\n"
            + "area[tm_url][status=PUBLISHED] {\n"
            + "  color: setting(\"tm_color_published\");\n"
            + "}\n"
            // Drafts are only found with a TM API token - see TmProjectSearch.fetchProjectList.
            + "area[tm_url][status=DRAFT] {\n"
            + "  color: setting(\"tm_draft_color\");\n"
            + "}\n"
            + "area[tm_url][setting(\"tm_fill\")] {\n"
            + "  fill-color: setting(\"tm_archivedcolor\");\n"
            + "  fill-opacity: 0.1;\n"
            + "}\n"
            + "area[tm_url][status=PUBLISHED][setting(\"tm_fill\")] {\n"
            + "  fill-color: setting(\"tm_color_published\");\n"
            + "}\n"
            + "area[tm_url][status=DRAFT][setting(\"tm_fill\")] {\n"
            + "  fill-color: setting(\"tm_draft_color\");\n"
            + "}\n"
            // The label is made of whichever parts are on, e.g. "#12256 Name (BUILDINGS; ROADS)". Mapping
            // types are shown as TM gives them, without the brackets when they're the only part.
            + "area[tm_url][setting(\"tm_show_number\")],\n"
            + "area[tm_url][setting(\"tm_show_name\")],\n"
            + "area[tm_url][setting(\"tm_label_types\")] {\n"
            + "  text: eval(trim(concat(\n"
            + "      cond(setting(\"tm_show_number\"), concat(\"#\", tag(\"project_id\")), \"\"),\n"
            + "      cond(setting(\"tm_show_name\") && has_tag_key(\"name\"), concat(\" \", tag(\"name\")), \"\"),\n"
            + "      cond(setting(\"tm_label_types\") && has_tag_key(\"mapping_types\"),\n"
            + "          cond(setting(\"tm_show_number\") || setting(\"tm_show_name\"),\n"
            + "              concat(\" (\", tag(\"mapping_types\"), \")\"),\n"
            + "              tag(\"mapping_types\")),\n"
            + "          \"\"))));\n"
            + "  text-position: center;\n"
            + "  font-size: 12;\n"
            + "  text-color: setting(\"tm_text_color\");\n"
            + "  text-halo-radius: 1;\n"
            + "  text-halo-color: #000000;\n"
            + "}\n";

    private BwMapPaintStyles() {
    }

    /**
     * An {@code icon: "data:image/svg+xml;base64,...";} line for the plugin's icon
     * {@code images/betterworkspace/<fileName>}, or nothing if it can't be read - see the note on
     * icons above {@link #MAPCSS}.
     */
    private static String iconLine(String fileName) {
        try (InputStream in = BwMapPaintStyles.class.getResourceAsStream("/images/betterworkspace/" + fileName)) {
            if (in == null) {
                Logging.warn("BetterWorkspace: icon " + fileName + " not found, the map paint style goes without it");
                return "";
            }
            return "  icon: \"data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(in.readAllBytes()) + "\";\n";
        } catch (IOException ex) {
            Logging.warn("BetterWorkspace: could not read icon " + fileName + ": " + ex);
            return "";
        }
    }

    /**
     * Makes sure {@link #MAPCSS} is registered as the map paint style {@link #NAME}: writes it to a
     * file under JOSM's user data directory and registers it via {@link MapPaintStyles}. Also removes
     * the separate styles earlier versions registered, which this one replaces.
     *
     * <p>Registration is by name, which on its own would make this a permanent no-op after the first
     * run - a later plugin update that changes the style would never reach users who already have the
     * old file. {@link #VERSION} guards against that: it's stored in JOSM's preferences once written,
     * and a mismatch means the on-disk file is stale, so it's rewritten and the existing
     * (already-registered, so still using the same URL and settings) source is reloaded in place
     * rather than re-added as a duplicate entry. A style the user turned off stays off.
     */
    static void ensureActive() {
        removeOldStyles();
        int installedVersion = Config.getPref().getInt(VERSION_PREF, 0);
        var existing = MapPaintStyles.getStyles().getStyleSources().stream()
                .filter(s -> NAME.equals(s.name))
                .findFirst();
        if (existing.isPresent() && installedVersion >= VERSION) {
            return;
        }
        try {
            File styleFile = new File(Config.getDirs().getUserDataDirectory(true), FILE_NAME);
            Files.writeString(styleFile.toPath(), MAPCSS, StandardCharsets.UTF_8);
            if (existing.isPresent()) {
                existing.get().loadStyleSource();
                MapPaintStyles.fireMapPaintStylesUpdated();
            } else {
                // A plain path, as JOSM itself stores local styles: with a file: URL, JOSM's watcher
                // for edited local styles fails with an error in the log.
                MapPaintStyles.addStyle(new SourceEntry(SourceType.MAP_PAINT_STYLE,
                        styleFile.getAbsolutePath(), NAME, NAME, true));
            }
            Config.getPref().putInt(VERSION_PREF, VERSION);
        } catch (IOException | RuntimeException ex) {
            Logging.warn("BetterWorkspace: could not register the \"" + NAME + "\" map paint style: " + ex);
        }
    }

    /**
     * Unregisters the separate styles of earlier versions and deletes their files and preferences.
     * Never throws: a problem here is logged, and the new style is set up regardless.
     */
    private static void removeOldStyles() {
        try {
            // Many styles have no name (s.name is null), e.g. ones added by URL - and List.of(...)
            // throws on contains(null) rather than returning false, so check for null first.
            List<StyleSource> old = MapPaintStyles.getStyles().getStyleSources().stream()
                    .filter(s -> s.name != null && OLD_NAMES.contains(s.name))
                    .toList();
            if (old.isEmpty() && OLD_VERSION_PREFS.stream().allMatch(p -> Config.getPref().get(p, null) == null)) {
                return;
            }
            for (StyleSource s : old) {
                MapPaintStyles.removeStyle(s);
            }
            File dir = Config.getDirs().getUserDataDirectory(false);
            for (String fileName : OLD_FILE_NAMES) {
                Files.deleteIfExists(new File(dir, fileName).toPath());
            }
            for (String pref : OLD_VERSION_PREFS) {
                Config.getPref().put(pref, null);
            }
        } catch (IOException | RuntimeException ex) {
            Logging.warn("BetterWorkspace: could not remove the plugin's old map paint styles: " + ex);
        }
    }
}
