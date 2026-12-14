# BetterWorkspace – JOSM Plugin

Workspace tweaks for JOSM, made for HOT Tasking Manager mappers, validators and project managers.
Everything lives in the **BetterWorkspace** menu in JOSM's menu bar, right after More tools
(**Alt+B**). Earlier versions had it as a submenu of More tools.

> [!TIP]
> Every menu item is a regular JOSM action: give it a keyboard shortcut in Preferences → Shortcuts,
> or add it to your toolbar via Preferences → Toolbar.

## Features

### Mapping and validation

| Feature | What it does |
|---|---|
| <img src="images/betterworkspace/tm-load-taskgrid.svg" width="20" height="20" alt=""> **Load HOT TM Task Grid** | Load a TM project's tasks grid as a data layer. Also including private and projects in draft you have access to, if you set your HOT TM API Token · [details](#hot-tasking-manager-task-grid-loading-privatedraft-projects) |
| <img src="images/betterworkspace/secondary-map-view.svg" width="20" height="20" alt=""> **Secondary Map View** | A second, view-only map window that follows the main view, with its own set of visible layers. Useful to compare imageries · [details](#secondary-map-view) |
| <img src="images/betterworkspace/batch-download.svg" width="20" height="20" alt=""> **Batch download v2** | Downloads OSM data into a new layer around every selected feature (or every feature in the layer), one at a time, with a progress bar and option to cancel mid download · [details](#batch-download-v2) |
| <img src="images/betterworkspace/esri-imagery-dates.svg" width="20" height="20" alt=""> **Load Esri Imagery Date Grid** | Esri World Imagery's real per-tile capture dates for the current view, drawn by the plugin's [map paint style](#betterworkspace-paint-style) in colors you can change · [details](#esri-imagery-date-grid) |
| <img src="images/betterworkspace/quick-tms.svg" width="20" height="20" alt=""> **Quick TMS** | Quickly loads a TMS link as an imagery layer without saving it in your settings · [details](#quick-tms) |

### Project planning

| Feature | What it does |
|---|---|
| <img src="images/betterworkspace/tm-find-projects.svg" width="20" height="20" alt=""> **Find HOT TM projects** | Every published and archived TM project that overlaps your area as a new layer and a CSV, with private and draft projects too if you've set your HOT TM API Token. Published, archived and draft projects get their own colors set by the plugin's [map paint style](#betterworkspace-paint-style) that you can change  · [details](#find-hot-tm-projects) |
| <img src="images/betterworkspace/split-area.svg" width="20" height="20" alt=""> **Split area into equal parts** | Divides an irregular area (e.g. a priority area) into X parts of equal size, as compact blocks or strips, in a new layer. Cuts always run north–south or east–west. Can be useful for creating MapSwipe projects, you can decide on amount of the splits based on the calculated area in the window. If toggle on "Make every part a separate multipolygon" it will be as polygon in QGIS/MapSwipe · [details](#split-area-into-equal-parts) |
| <img src="images/betterworkspace/save-areas-geojson.svg" width="20" height="20" alt=""> **Save areas as separate GeoJSON files** | One polygon file per area, useful when splitting AOI to create MapSwipe projects · [details](#save-areas-as-separate-geojson-files) |

### Settings and shortcut tools

| Feature | What it does |
|---|---|
| <img src="docs/images/validation-rules.svg" width="20" height="20" alt=""> **Manage validation rules** | Additional validator check rules with separate UI to toggle each on or off, in fast "Regular" and heavier "Possibly slow" groups · [details](#validation-rules) |
| <img src="images/betterworkspace/tm-set-token.svg" width="20" height="20" alt=""> **Set HOT TM API Token** | Stores your personal TM token (in plain JOSM preferences same as built in OSM user token) which is being used to show private and draft projects in Load HOT TM Task Grid and Find HOT TM projects features · [details](#hot-tasking-manager-task-grid-loading-privatedraft-projects) |
| <img src="images/betterworkspace/arrange-panels.svg" width="20" height="20" alt=""> **Arrange side panels** | Changes the top-to-bottom order of the panels docked on the right, remembered across restarts |
| **Toggle active layer visibility** | Shows or hides the active layer. Recommend to set as keyboard shortcut |
| **Multivalidation prep** | Adds the task borders from the layer below to the todo list, for paging through tasks while validating. Recommend to set as keyboard shortcut · [details](#multi-validation-prep-and-the-todo-plugin-bridge) |

### Also improves JOSM's other tools

| Where | What changes |
|---|---|
| **Authors** panel | Right-click → **Select objects** (JOSM itself only offers "Copy") |
| **Tags/Memberships** panel | Right-click → **Create filter from Key/Value**|
| **todo** plugin | **Marking an item done** keeps it in the list, greyed out, instead of removing it · [details](#keeping-completed-todo-items-visible) |
| Imagery from a **HOT TM project** | The project manager can set imagery offset and for custom imagery also name that are applied automatically · [details](#hot-tasking-manager-imagery-offset) |
| **WebP imagery** | Now works in JOSM, otherwise doesn't work natively · [details](#webp-imagery) |
| **Status bar** on the bottom | Next to measured distance adds an area field that shows the area of the selected closed ways or multipolygons · [details](#area-in-the-status-bar) |

## Validation rules

**Manage validation rules...** opens a dialog with one checkbox per rule. All rules are **off by
default**. A change applies straight away; there's no separate Apply step. Hover a rule in the
dialog to see its full description. Each rule reports its findings as warnings in JOSM's Validation
results panel.

**Regular rules** – fast checks:

- **Hamlet/village building count mismatch** – a `place=hamlet` or `place=village` node whose
  residential area has the wrong number of buildings for it: a hamlet should have fewer than 15, a village 15 or more.
- **Residential landuse without place node** – a `landuse=residential` area with no `place=*` node inside.
- **Residential landuse with multiple place nodes** – a `landuse=residential` area with more than one `place=*` node inside. Not always an error.
- **Place node outside residential area** – a `place=*` node that isn't inside any
  `landuse=residential` area. `place=isolated_dwelling` and `place=locality` are skipped, as they normally sit outside.

**Possibly slow rules** – heavier geometry checks over many objects at once. They may take noticeably longer on large downloads or slower machines. Handy for third-pass validation, but not limited to it:

- **Highway classification mismatch** – a highway whose two ends both connect end to end to highways of the same other class. E.g. in unclassified – path – unclassified, the path is flagged.
- **Residential area without a highway** – a `landuse=residential` area that no highway passes through or touches. Possibly more useful for project creation then validation
- **Overlapping landuse areas** – `landuse=*` areas that really overlap. Shared edges don't count,  e.g. an area that exactly fills another area's hole. Unlike JOSM built in check for this same issue this one should not have any false positives.
- **Building overlapping residential landuse** – a building that crosses the edge of a `landuse=residential` area, instead of sitting fully inside or outside it. Unlike the regular check for this same issue, this one includes landuse mapped as multipolygons

## HOT Tasking Manager task grid loading (private/draft projects)

- Get your personal token from the TM website: **tasks.hotosm.org → Settings → enable "Expert
  mode" → API Key** card. Pasting the copied "Token xxx" text or just the token itself both work.
  It's stored via JOSM's own preferences, the same mechanism JOSM uses for its own OSM OAuth token.
- The token expires roughly 7 days after your last TM login — re-copy it periodically.
- **Load HOT TM Task Grid...** works for public projects too (no token needed), so it's a drop-in
  replacement for the Ctrl+L workflow either way, and remembers the last project ID you entered.

## Find HOT TM projects

Are you creating a new HOT TM project and want to know which HOT Tasking Manager projects are/were in your area of interest (AOI)? Select one or more polygons - closed ways
and/or multipolygons, e.g. admin 2 boundary - and click **Find HOT TM projects**. Every
**published and archived** project whose area of interest (AOI) overlaps the selection is loaded as
a new layer, "HOT TM projects – <area name>":

- **One object per project**: a closed way, or a multipolygon when the AOI has several parts or
  holes. Its tags are `project_id`, `name`, `status`, `private`, `organisation`, `campaigns`,
  `author`, `created`, `last_updated`, `percent_mapped`, `percent_validated`,
  `percent_bad_imagery`, `mapping_types`, `database`, `changeset_comment` and `tm_url`.
- **The layer can't be uploaded, and OSM data can't be downloaded into it**.
- Projects are drawn by the plugin's [map paint style](#betterworkspace-paint-style)
  "BetterWorkspace paint style", added the first time: published projects red, archived orange,
  drafts purple, each labelled with its project number ("#12256"). Under its Style settings → **HOT TM projects** you can
  change the colors, turn the fill off, and choose what the labels show: the project number, its
  name and its mapping types, each on or off, e.g. "#12256 Project name (BUILDINGS; ROADS)".
- The results dialog shows the counts and offers **Save as CSV...**. The CSV has one row per
  project, with the layer's tags plus `priority`, `difficulty`, `country_tag`, `aoi_km2`,
  `overlap_km2`, `overlap_pct` (the share of the project inside your area) and `fully_inside`. It
  opens with accents intact in Excel. Its default name is `<area name>_TM_projects_<date>.csv`.
- With your [TM API token](#hot-tasking-manager-task-grid-loading-privatedraft-projects) set,
  **private projects you have access to** and **draft projects you manage** are searched too. If TM
  rejects the token (it expires after about a week), the search carries on with public projects
  and says so.
- Outlines that only touch your area don't count. An overlap must have some area.

### How it finds projects

The TM API can't search by area. Its project list gives only each project's centre point, and each
outline is a separate request. Checking every project would mean ~16,500 requests per search.
Checking only projects centred nearby misses projects split into scattered parts, and very large
ones: about 4% of projects reach more than 165 km from their centre. So the plugin ships with an
index of every public published and archived project's bounding box
(`data/betterworkspace/tm-aoi-index.csv`), and a search goes like this:

1. Download TM's current project list (one request, ~2 MB). This keeps the search up to date
   with projects archived, deleted or published since the index was built.
2. Pick the candidates. A project in the index is a candidate if its bounding box overlaps your
   area itself, not just your area's bounding box. A project that isn't in the index (published
   after the index was built, or private or draft) is a candidate if its centre is within ~220 km
   of your area's bounding box.
3. For each candidate, one at a time: download its outline and test it exactly against your area.
   For each one that overlaps, download its details.

For example, Chad's Wadi Fira province (~52,000 km²) has 24 candidates, 21 of which overlap: 46
requests in under 30 seconds. With more than 200 candidates the plugin asks before going on; with
more than 1,500 (roughly a large country) it refuses, to keep the load on the Tasking Manager low.

Areas (`aoi_km2`, `overlap_km2`) are measured on the WGS84 ellipsoid, as GIS tools do.

**Limits:**
- Projects newer than the index, and private and draft projects, are found by the ~220 km centre
  check. A very spread-out one centred farther away can be missed. Each plugin release ships a
  refreshed index.
- The check uses each project's AOI. If a project's task squares weren't clipped to the AOI, they
  can reach slightly beyond it.
- Draft projects are searched only with your TM API token, and only those you manage.

### Updating the index (done by Patrik once per plugin release)

Run `update-tm-index.bat` (Windows) or `./update-tm-index.sh` **before each release**, then commit
`data/betterworkspace/tm-aoi-index.csv`. It needs a JDK 17+ and `lib/josm-tested.jar` (for its JSON
library), the same as `build.bat`. `build.bat` / `build.sh` copy the index into the jar and stop if
it's missing.

The tool (`tools/UpdateTmAoiIndex.java`) downloads TM's current list and drops projects that are no
longer public. It then fetches the outlines of projects that aren't in the index yet, so a refresh
only costs as many requests as there are new projects. It's built to be gentle on TM:
- It never sends a token, so private and draft projects can't end up in the index. A project that
  goes back to draft or private is dropped on the next refresh.
- One request at a time, at most ~3 a second.
- On HTTP 429 it waits the `Retry-After` TM asks for (60 s if none). On server errors it backs off
  for 10, 30 and 90 s.
- It stops after 5 projects in a row fail.
- Progress is saved every 250 projects, so a stopped run resumes where it left off.
- A few TM outlines were drawn on a map scrolled round the world (e.g. at 440° east); their boxes
  are shifted back within ±180°, as the plugin does with the outlines themselves.

The first full build (16,493 projects, December 2026) took about 1 hour 40 minutes, with no errors
or slow-down requests from TM. A refresh with nothing new takes a few seconds.

## Split area into equal parts

Want to divide a large or irregular area - a priority area, a district - into roughly equal pieces,
e.g. one per mapping team or one per TM project? Select it - one closed way or one multipolygon - and
click **Split area into equal parts...**:

- Choose the **number of parts** (2–100) and their **shape**:
  - **Compact blocks**: the area is halved again and again (in proportion, for odd numbers), each
    time across whichever cut is shorter, so the parts come out roughly square. They're numbered
    north before south and west before east.
  - **Strips**: vertical (side by side, numbered west to east) or horizontal (stacked, numbered
    north to south).
- The parts are equal in **true area**, measured on the WGS84 ellipsoid as GIS tools do, to within
  0.01%. Every cut runs exactly north-south or east-west, whatever the area's shape or rotation -
  a long diagonal area isn't cut across its own length.
- **Name the parts**: prefilled with the area's name. Each part is named "<name> part 03 of 10"
  (zero-padded, so they sort in order), or "Part 03 of 10" if the name is left empty.
- The parts go into a new layer, "<name> – 10 parts". Each part is one object tagged `name`,
  `part`, `parts` and `area_km2`, and neighbouring parts share their border nodes:
  - By default each part is a **closed way**. A part with a hole, or in more than one piece,
    can't be a single closed way, so it's a multipolygon anyway.
  - Tick **Make every part a separate multipolygon** to make each part its own multipolygon (tags on
    the relation, untagged member ways) - then even JOSM's own File → Save As GeoJSON saves them as polygons.
    [Save areas as separate GeoJSON files](#save-areas-as-separate-geojson-files) saves polygons
    either way.
- A straight cut across a wiggly border can leave a part in more than one piece. It's still one
  object (a multipolygon) with the right area, and you're told which parts it happened to.
- It's an ordinary data layer: nothing is uploaded unless you upload it. Your choices (except the
  name) are remembered.

## Save areas as separate GeoJSON files

**Save areas as separate GeoJSON files...** writes each selected area - closed way or multipolygon -
to its own `.geojson` file, in a folder you choose. With nothing selected, it offers to save every
area in the active layer. Made for the parts of [Split area into equal parts](#split-area-into-equal-parts),
but it works for any areas.

- **File names** come from each area's `name` tag (or a `Name` / `NAME` key, as in boundaries
  imported from GIS files): "Wadi Fira part 03 of 10" → `Wadi_Fira_part_03_of_10.geojson`.
  - Spaces and the characters Windows doesn't allow in file names (`\ / : * ? " < > |`) become `_`;
    other letters, accents and non-Latin scripts included, are kept as they are. Names are cut to
    100 characters, and Windows' reserved names (`CON`, `NUL`, `COM1`, ...) get a leading `_`.
  - Areas without a name become `area_1.geojson`, `area_2.geojson`, ...
  - Repeated names (upper/lower case ignored, as Windows does) get `_2`, `_3`, ...
  - Numbers and suffixes follow the areas sorted by name, then by OSM id - so it doesn't matter in
    which order you selected them.
- Each file is a FeatureCollection with one feature: a **Polygon**, or a **MultiPolygon** for an
  area in several pieces, holes included - so QGIS shows polygons. (JOSM's own GeoJSON export
  saves a closed way as a line unless the map style draws it as an area.) Rings follow RFC 7946
  (outer rings counter-clockwise, holes clockwise), with 7 decimals.
- Properties are the area's tags (without a multipolygon's `type`). Numbers such as `part` and
  `area_km2` are written as numbers, so they sort as numbers.
- If some of the files already exist in the folder, you're asked once before they're replaced.
- The files are written in the background. When that takes more than a moment, a progress bar
  shows "Saving GeoJSON file 37 of 1,200..." (also on the taskbar icon); **Cancel** stops after
  the current file, and you're told how many were saved.

## HOT Tasking Manager imagery offset

When a project manager sets an imagery offset for a TM project, only iD applies it automatically
today - JOSM users locking a task and opening it in JOSM don't get it (a stopgap until JOSM core's
`/imagery` remote-control command supports an offset param; see
[hotosm/tasking-manager#6873](https://github.com/hotosm/tasking-manager/issues/6873)). This plugin
closes that gap: when TM's "open in JOSM" sequence brings in the task's data and imagery, it applies
the project's configured offset via JOSM's own imagery-offset mechanism - the same thing as picking
a bookmark from an imagery layer's right-click **Offset** menu, just automatic. A short notification
confirms when it's applied. Projects with no offset configured are unaffected.

There are two ways to set the offset, checked in this order:

1. **Appended to the imagery URL itself**, in TM's **Imagery** tab - add `#offset=east,north` (in
   meters) to the very end of your custom TMS/WMS URL, e.g.
   `https://example.com/{z}/{x}/{y}.png#offset=-12.34,9.87`. This is inert for actual tile loading - a URL
   fragment is never sent to the tile server, only ever read client-side - so it doesn't affect the
   imagery itself. **Use this for custom imagery projects**.
2. **TM's own "Additional iD URL parameters" field**, in the project's **Metadata** tab - e.g.
   `disabled_features=buildings&offset=-10,5`. This is the field TM already uses for iD; the plugin
   reads it via the TM API, which for a **private** project needs your personal HOT TM API token
   (see below) - and since that token expires roughly every 7 days, this option is friction for
   private projects specifically. Fine for public projects, or if you can't change the
   imagery URL, when using free public imagery like Bing or Esri.

Either way, the two numbers (east first, then north, in meters) can be separated by a comma or a
semicolon, with or without spaces: `-3.15,1.90`, `-3.15, 1.90` and `-3.15; 1.90` all work. Use a dot
for decimals. If an offset is there but can't be read (e.g. `-3,15;1,90` with decimal commas), a
warning tells you so and no offset is applied.

Turn the whole feature off via the `betterworkspace.tmimageryoffset.enabled` preference (on by
default) in JOSM's own **Preferences → Advanced Preferences**.

### Changeset source name for custom imagery

TM hands a custom imagery URL to JOSM as the layer's title too, so by default the raw URL ends up as
the changeset `source` tag on upload. Add `name=...` to the URL fragment to use a readable name
instead, e.g. `https://example.com/{z}/{x}/{y}.png#offset=-12.34,9.87&name=Drone imagery 2026` - or
without an offset, `https://example.com/{z}/{x}/{y}.png#name=Drone imagery 2026`. A second `#`
(`...#offset=-12.34,9.87#name=Drone imagery 2026`) works too. The name is used both as the layer's
title in the Layers panel and as the upload `source` tag. This works independently of the offset preference above.

## WebP imagery

JOSM can't display `.webp` imagery on its own, because Java has no WebP decoder. BetterWorkspace
includes one ([TwelveMonkeys](https://github.com/haraldk/TwelveMonkeys), BSD-3-Clause), so WebP
TMS/WMS/WMTS layers just work. There's nothing to enable, and nothing is downloaded at runtime.

Only the WebP decoder is added. Every other image format is still read exactly as before.

## Batch download v2

**Batch download v2** downloads OSM data into a new layer around every selected feature in the active
layer, or every feature in it if none are selected. No dialog - it starts immediately, with no buffer and always
into a fresh "Batch downloaded" layer. A standalone node that's already part of another
selected way/relation is skipped, since downloading around it individually would just be redundant.
With more than 100 features you'll get a heads-up that it may take a while before it starts.

Same idea as the separate [josm-batch-downloader](https://gitlab.com/Jamalek/josm-batch-downloader)
plugin, with one difference: **it runs quietly in the background.** Each per-feature
download uses JOSM's `NullProgressMonitor` instead of leaving the monitor unset. An unset monitor
makes JOSM fall back to its own `PleaseWaitProgressMonitor` popup for *every single download* — with
one download per feature, that means the JOSM window keeps grabbing focus and coming to the front for
the whole run, making the rest of your computer unusable in the meantime (this is what
josm-batch-downloader does, and why). `NullProgressMonitor` has no UI at all, so only this action's
own status dialog is shown, and you can keep working in other windows while it downloads.

Its progress dialog has a **Cancel** button (also triggered by the window's close button or Esc) -
aborts whichever download is currently in flight, disposes the dialog, and tells you how many
features got downloaded before you stopped it. Whatever was downloaded up to that point stays in
the new layer.

The dialog's bar shows how many features are done, and the same progress appears on JOSM's taskbar
button on Windows (or its dock icon on macOS), so you can follow a long run while JOSM is minimized
or behind other windows. Most Linux desktops don't support taskbar progress, so there it's only
shown in the dialog.

## Quick TMS

**Quick TMS...** previews a TMS layer without going through JOSM's own **Preferences → Imagery → +TMS**, which
always writes the new entry into your persisted imagery list whether you wanted to keep it or not.

- By default the layer only lives in the current session — closing it or quitting JOSM just drops
  it, nothing touches your saved imagery list. Checking **Pin to my imagery list** before clicking
  Add Layer adds it to your list of imagery same as if you would go Preferences → Imagery → +TMS.
- The URL field requires a zoom placeholder (`{zoom}` or `{z}`) plus both `{x}` and `{y}` — checked
  live as you type, with the "Add Layer" button disabled until it's satisfied.
- Name is optional — leaving it blank uses the URL as the layer's name.
- A generic TMS URL has no known coverage area, so JOSM's own right-click **Zoom to layer** would
  otherwise zoom out to the whole world. Quick TMS captures your current map view as the new
  layer's bounds when you click Add Layer, so a later **Zoom to layer** returns you to roughly where
  you were looking instead — so add the layer while already looking at roughly the right place.

## Esri Imagery Date Grid

**Load Esri Imagery Date Grid...** queries Esri's own "Citations" footprint
layer (the same metadata source [esri-imagery-date-finder](https://martinedoesgis.github.io/esri-imagery-date-finder/app.html)
uses) for the current map view, and adds the footprints as a data layer - click any polygon to see its
real acquisition date (`date`, e.g. `2025-09-06`) plus resolution, accuracy and source in the tags panel.

- Scoped to the current view and capped at 50 km across - Esri's own server already caps each query at
  100 footprints, so a much larger area would silently come back incomplete rather than heavier to fetch.
  Zoom in and retry if asked.
- If a (still <50 km) view is dense enough to hit that 100-footprint cap anyway, you're warned that the
  grid is incomplete rather than shown a silently partial one.
- Each footprint's date is also drawn directly on the map (not just in the tags panel), via the
  plugin's [map paint style](#betterworkspace-paint-style) "BetterWorkspace paint style",
  added the first time this runs. It only draws objects with the attribute "SRC_RES", so it's safe
  to leave enabled permanently.
- Text and outline color can be changed under Map Paint Styles window → right click
  "BetterWorkspace paint style" → Style settings → **Esri imagery dates** (defaults: white `#FFFFFF`
  text, orange `#FF9933` outline)

**A date only applies at the zoom level its footprint covers.** World Imagery isn't one uniform
image - it's a resolution-stratified mosaic, so the same spot commonly has several *overlapping*
footprints with different dates, each only the actual visible imagery within its own zoom range
(e.g. a high-resolution capture that replaces an older, undated low-res basemap only once you're
zoomed in past a certain level - confirmed directly against Esri's service, which exposes this as
`MinMapLevel`/`MaxMapLevel`). This plugin tags that range as `esri_zoom_min`/`esri_zoom_max`
instead (replacing Esri's raw fields rather than duplicating them, so there's one place to look,
not two names for the same thing).

By default the on-map label is still just the plain date, e.g. `2025-12-20`, to keep the map
uncluttered. Turn on **Show zoom levels next to the date** (Map Paint Styles window → right click
"BetterWorkspace paint style" → Style settings → Esri imagery dates) to show the zoom range alongside it
instead, e.g. `2025-12-20 (z=12-19)` - handy
when you suspect the imagery differs by zoom and want to check without opening the tags panel for
every footprint.

## BetterWorkspace paint style

The layers the plugin creates (the Esri imagery date grid and the HOT TM projects) are drawn by one
map paint style, **"BetterWorkspace paint style"**, which the plugin adds the first time you load
one of them. It only draws the plugin's own layers (objects with `SRC_RES` or `tm_url`), so it's
safe to leave enabled.

Right-click it in the **Map Paint Styles** panel → **Style settings** to change how they look:

| Submenu | Settings (defaults) |
|---|---|
| Esri imagery dates | Date outline color (orange `#FF9933`), Date text color (white), Show zoom levels next to the date (off) |
| HOT TM projects | Published project color (red `#D73F3F`), Archived project color (orange `#E07B26`), Draft project color (purple `#9B59B6`), Fill project areas (on), Label text color (white), Show project number (#id) (on), Show project name (off), Show mapping types (off) |

The three "Show ..." label settings of HOT TM projects work independently: a label shows whichever
parts are on, e.g. `#12256`, `#12256 Project name` or `#12256 Project name (BUILDINGS; ROADS)`.
JOSM adds its own **Toggle all settings** item to the top of each submenu.

Up to 1.3.7 the plugin added a separate "BetterWorkspace: Esri Imagery Dates" style. It's removed
automatically the first time "BetterWorkspace paint style" is added. Colors you had changed in the
old style go back to the defaults once.

## Secondary Map View

A second, view-only map window with its own checkbox list of layers, opened/closed via
**Secondary Map View**. It stays in sync with the main view's position/zoom, but has its own independent set of which layers are shown — checking a
box here never changes what's shown in the main Layers panel, and vice versa.

One exception: **Toggle active layer visibility** (see above) also flips that same layer's
checkbox here, if this window is open, so that one shortcut affects both windows at once. Any
other way of changing a layer's visibility (the main Layers panel, or a checkbox here) still only
affects the one window it was changed in.

## Area in the status bar

JOSM's bottom status bar gets an extra **area** field right after distance, so it reads latitude,
longitude, heading, angle, distance, area, name. It shows the area of the selected closed ways (or,
with only relations selected, multipolygons), and `--` when there's nothing with an area. It's
calculated exactly like the measurement plugin's **Selection Area**, so both always show the same
number.

## Multi-validation prep and the todo-plugin bridge

**Multi-validation prep** looks at the layer directly below the currently active one in the Layers
panel, switches to it, selects all its ways, hands them to the todo plugin, then switches back. Works with the standard "todo" plugin or any compatible fork; if no matching todo dialog is found, it throws a warning instead of failing silently.

### Keeping completed todo items visible

Normally, marking an item done in the todo plugin removes it from the list entirely. This plugin
changes that so a marked-done item instead:

- stays in the list, at its original position, grayed out
- has the list automatically select and scroll to the next item, without circling back to the
  first (already-done) item once you mark the last one
- keeps the "done/total" count in the todo list's title accurate

You can turn this feature off by changing status of `betterworkspace.todo.keepdone` preference (on by default) in JOSM's own
**Preferences → Advanced Preferences** 

## Menu structure

In the menu bar: File, Edit, View, Mode, Tools, More tools, **BetterWorkspace**, Data, ...

```
BetterWorkspace
├── Load HOT TM Task Grid...
├── Secondary Map View
├── Batch download v2
├── Load Esri Imagery Date Grid
├── Quick TMS...
├── ───────────────
├── Find HOT TM projects
├── Split area into equal parts...
├── Save areas as separate GeoJSON files...
├── ───────────────
├── Manage BetterWorkspace validation rules...
├── Set HOT TM API Token...
├── Arrange side panels...
├── Toggle active layer visibility
└── Multivalidation prep (add task borders to todo)
```


## External services & responsible use

This plugin talks to two external HTTP APIs - the HOT Tasking Manager API and Esri's World Imagery
"Citations" service. Both are called **only in direct response to a menu click**: nothing in this
plugin polls, auto-refreshes, retries endlessly, or runs on any kind of timer or schedule.

|  | HOT Tasking Manager: task grid | HOT Tasking Manager: find projects | Esri World Imagery (Citations) |
|---|---|---|---|
| Triggered by | **Load HOT TM Task Grid...** | **Find HOT TM projects** | **Load Esri Imagery Date Grid...** |
| Requests per click | 1 | 1 for TM's project list (reused for 15 minutes, so searching again doesn't download it again), then 1 per candidate project (its outline) and 1 more per overlapping project (its details) - **one at a time, at most 2 a second**, and only one search at a time | 1 |
| Query scope | One project's task grid | Only candidates: projects whose bounding box (from the [bundled index](#how-it-finds-projects)) overlaps the selected area, or - for projects not in the index - whose centre is within ~220 km of it | Current map view only |
| Client-side size cap | n/a (a task grid is already small) | above 200 candidates the user is asked first, with a time estimate; above 1,500 the search is refused ("select a smaller area"). **Cancel** stops at once | refused outright above 50 km across the view |
| Server-side cap | n/a | n/a | Esri caps every response at 100 features (`maxRecordCount`) regardless - detected via `exceededTransferLimit` and reported to the user rather than silently shown as an incomplete grid |
| Fields requested | n/a (task grid GeoJSON as-is) | n/a (TM's project list, project outline and project summary as-is) | only the 6 fields actually used, via `outFields=...` - never `outFields=*` |
| When the server struggles | the error is shown | a request is retried at most twice (after 2 s and 5 s); HTTP 429 waits the `Retry-After` TM asks for (up to 60 s, otherwise it stops); **the whole search stops after 3 projects in a row fail**, and says the results are incomplete | the error is shown |
| Timeouts | 15s connect / 30s read | 15s connect / 60s read (the project list is ~2 MB) | 15s connect / 30s read |
| Identifies itself | `User-Agent: BetterWorkspace-JOSMPlugin/<version>` | same | same |

The bounding-box index that **Find HOT TM projects** relies on ships inside the plugin, so users'
plugins never rebuild it. It's refreshed by the maintainer before a release, with its own
rate-limited tool - see [Updating the index](#updating-the-index-maintainers).

The 50 km cap on the Esri query is doing two jobs at once: it keeps each request small, and it avoids
the alternative failure mode of a large view silently coming back truncated at Esri's 100-feature limit
and being misread as "no recent imagery here" - see [Esri Imagery Date Grid](#esri-imagery-date-grid)
below for the full reasoning.

Your HOT TM API token (see below) is the only credential this plugin ever sends anywhere, and it's only
ever sent to the HOT Tasking Manager API itself, over HTTPS.

## Credits

This plugin was built with the help of Claude, Anthropic's AI chatbot, used throughout for design,
implementation, and debugging.

WebP support comes from [TwelveMonkeys](https://github.com/haraldk/TwelveMonkeys) by Harald
Kuhr, bundled under the BSD 3-Clause License. Its license text ships inside the plugin jar as
`META-INF/LICENSE-TwelveMonkeys.txt`, and in this repo as `lib/twelvemonkeys/LICENSE.txt`.

## Architecture

| File | Purpose |
|---|---|
| `BetterWorkspacePlugin.java` | Entry point, builds the "BetterWorkspace" menu in the menu bar (after More tools) |
| `ArrangePanelsDialog.java` / `PanelReorderer.java` | Reorder the docked side panels; order remembered across restarts |
| `LoadTmTaskGridAction.java` | Loads a HOT TM project's task grid, including private/draft projects |
| `FindTmProjectsAction.java` / `TmProjectSearch.java` | Find HOT TM projects: selection, progress, layer, results dialog and CSV / the search itself (bundled index, TM requests, overlap geometry), with no UI so it can be tested on its own |
| `AreaSelection.java` | Reads the closed ways and multipolygons out of a selection - shared by Find HOT TM projects, Split area and Save areas |
| `SplitAreaAction.java` / `AreaSplitter.java` | Split area into equal parts: selection, options dialog, layer / the cutting itself (equal-area cuts along meridians and parallels, ring clipping, closed ways / multipolygons sharing border nodes), with no UI so it can be tested on its own |
| `SaveAreasGeoJsonAction.java` / `GeoJsonAreaExport.java` | Save areas as separate GeoJSON files: selection, folder, replace prompt, background saving with progress / each file's contents (Polygon or MultiPolygon, RFC 7946 rings) and safe, unique file names |
| `tools/UpdateTmAoiIndex.java` | Builds and refreshes the bundled `data/betterworkspace/tm-aoi-index.csv` (run via `update-tm-index.bat`/`.sh`); not part of the plugin jar |
| `TmImageryOffsetSync.java` | Auto-applies a HOT TM project's imagery offset when its task is opened in JOSM |
| `WebPSupport.java` | Registers the bundled TwelveMonkeys WebP decoder (`lib/twelvemonkeys/`, merged into the jar by `build.bat`/`build.sh`) with Java, so JOSM can read `.webp` tiles |
| `SetTmApiTokenAction.java` / `TmApiToken.java` | Save/use your personal HOT TM API token |
| `ToggleActiveLayerAction.java` | Toggle the visibility of the currently active layer |
| `MultiValidationPrepAction.java` / `TodoBridge.java` | Select the layer-below's ways and hand them to the todo plugin |
| `TodoBehaviorSync.java` | Keeps marked-done todo items visible instead of removed - see [Keeping completed todo items visible](#keeping-completed-todo-items-visible) |
| `QuickTmsAction.java` / `QuickTmsDialog.java` | Preview a session-only TMS imagery layer |
| `LoadEsriImageryDatesAction.java` | Loads Esri World Imagery's real acquisition-date footprints for the current view |
| `BwMapPaintStyles.java` | The plugin's one map paint style, "BetterWorkspace paint style" (Esri imagery dates, HOT TM projects), with its style settings; adds it and removes the separate styles of earlier versions |
| `ProgressDialog.java` | Shared "please wait" dialog, with progress on the taskbar icon, used by the HTTP-loading actions above, Batch download, Split area and Save areas |
| `SecondaryMapViewAction.java` / `SecondaryMapViewFrame.java` | A second, view-only map window |
| `AuthorSelectHook.java` | Adds "Select objects" to the built-in Authors panel's right-click menu |
| `CreateFilterFromTagAction.java` | Adds "Create filter from Key/Value" to the built-in Tags/Memberships panel's right-click menu |
| `ManageValidationRulesAction.java` / `ValidationRulesDialog.java` | Dialog to toggle the validation rules below on/off |
| `validation/BwValidationConfig.java` / `BwTest.java` | Registry, on/off persistence, and shared base class for the validation rules |
| `validation/ResidentialMultiplePlaceNodes.java`, `HamletVillageTaggingMismatch.java`, `ResidentialWithoutPlaceNode.java`, `PlaceNodeOutsideResidential.java`, `HighwayClassificationMismatch.java`, `ResidentialWithoutHighway.java`, `OverlappingLanduseAreas.java`, `BuildingOverlappingResidentialArea.java` | The validation rules themselves |
| `validation/BwResidentialArea.java` / `BwLanduseArea.java` | Shared geometry helpers (ring-stitching, point-in-polygon, hole-aware overlap) used by the rules above |

