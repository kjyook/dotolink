# Seoul Forest / Seongsu illustrated map

A6 local prototype, 2026-10-01. Extent `[127.0298, 37.53744728314696, 127.0642, 37.5526]`, about 3.04 × 1.69 km. No runtime AI, new tile server or image downloads. The same live MapTiler map supplies labels and existing place interaction below/above the coordinate-bound artwork.

## Artwork and provenance

`source/grid.json` binds sixteen neighboring 4×4 panels to one EPSG:3857 extent and the pinned public `../source/seongsu-input.json` snapshot. `generator/regional_art_guide.py` draws development guides from those public geometries. OSM-derived geography is © OpenStreetMap contributors, ODbL 1.0; see `../source/provenance.json`. Generated roofs and planting are artistic interpretations, not observations of individual trees, roof types, facilities or surveyed building pixels.

The current **painted-image composition** restores the original sixteen 1683×935 generated map paintings and the accepted 1254×1254 200m painting. `generator/regional_art_master.py` places those complete painted images at their recorded Mercator extents, incorporates the boundary painting edits, and produces one 20000×11111 offline canvas. It does not synthesize roads, roof planes, terrain fills, or tree sprites. The rejected procedural master and its material/sprite experiments are removed from this path. The separate 도토링크/형상 vector modes are unchanged.

`source/master.json` binds every painted original, placement, digest and final JPEG. All runtime LODs sample this same composed painting, including the original 200m view at its original world extent. The larger working canvas retains the focus artwork's detail; enlarging the regional originals does **not** create new detail.

Twenty shared boundary crops in `source/repairs/` were edited with image_gen against matching coordinate guides: six vertical joins, nine horizontal joins, four edges of the original 200m painting, and a river-road crossing follow-up. `regional_art_stitch.py` quilts the edited strip into the original using matching irregular edges and a two-pixel antialias; it does not draw geography, insert tree sprites or blur a wide seam. The runtime uses only pages cut from the resulting single master. Source crops, guides, prompts, edited painting hashes and their registered master envelopes are recorded in `master.json`.

Four whole-object painting edits in `source/landmarks/` refine Eungbong, Ttukseom and Seongsu stations and remove three clipped roof fragments erroneously covering paths south of Eungbong. Station edit ownership follows the pinned train_station footprints with a narrow eaves/shadow margin; the muted canopies and visible rails are a stylistic interpretation, not a platform survey. Offline masks retain surrounding original pixels and keep the complete edited object together. Every input, guide, mask, prompt and painted output is hashed in `paintedRetouches`; all LODs inherit the same changes.

Geographic crop registration and shared pixel sampling are checked. Fixed image corners, hashes and sampling tests do not prove that every AI-painted building pixel matches its surveyed footprint. Full internal geographic registration remains a limitation of this prototype. The original style is retained, and further visual corrections continue by editing the paintings themselves. `source/style-study/` is an unconsumed illustration study, not a runtime page.

## Viewer controls

The opt-in local pilot starts in 형상 with artwork off. The top-right 도토리 지도 switch toggles artwork in the same camera; mode and region comparison bars are removed per the owner’s 2026-10-01 final UI instruction. Selection is session-local. Zooming far out or leaving coverage keeps the switch on while showing geometry. Existing opt-in deployment and provider gates are unchanged.

## Local pages and loading

`generator/regional_art_pages.py` (Pillow 12.3.0) exports 4 overview tiles (z14/768px), 8 middle tiles (z15/1024px), 28 detail tiles (z16/1024px) and 4 focus tiles (z18/760px), plus 2px sampling gutters (4px for focus). All pages derive from the same fixed artwork. Total runtime encoded size: recorded in `manifest.json` and checked against the 96 MiB limit. Each page is at most 1028 pixels on its longest axis. `art-modules.ts` imports only those 44 files. The full atlas is not decoded on device.

Metadata selection runs on viewport idle. Zoom14 shows overview,14.2 selects middle pages and15 selects detail; focus remains available from17. Raster opacity stays1 because fading individual overlapping pages would create dark seam bands. Far zoom or leaving the region removes raster pages and shows the same presentation as 형상, while 도토리 지도 stays selected. Zoom never remounts the map, changes camera or refetches its style.

Selected, preparing and replacing pages are charged as a unique-ID union: at most 13 sources/layers and 32 MiB width×height×4 estimate. If the whole desired LOD cannot fit, the whole viewport uses a coarser parent with overview coverage, not a random subset. Image dimension checks are serial within one 3-second batch. A session-owned native probe slot survives cancellation/epoch retirement until its actual callback settles, because Image.getSize offers no native cancellation. No new measurement overlaps that slot; geometry remains available. Success/failure history stores bounded IDs, not decoded bitmaps. Explicit retry uses the existing once-per-session budget.

Each page has logical coverage aligned to a full slippy/Mercator tile, plus a small overlapping draw envelope. `logicalCorners`/`mercatorBounds` stay nonoverlapping while `corners`/`renderMercatorBounds` include sampled neighbor pixels at unchanged pixel pitch. Region edge tiles use transparent PNG padding, with content bounds distinct from the quad envelope; interior tiles use JPEG. This removes the triangular omissions observed with arbitrary quads on the installed iOS renderer. Focus tiles sample the regional master directly in world coordinates; their selection extent remains the historical 200m area, while padded tile draws contain the same neighboring master pixels.

Page selection keeps ImageSources stable and installs freshly identified child raster layers in overview → LOD → focus order below live labels; equal selection leaves them mounted. Settled region-change events directly update art demand because native full-render callbacks can arrive earlier. Temporary transition pressure releases the old set before upgrade without latching an asset failure. If a displayed coarse set blocks its own detailed replacement, the loader releases to the already mounted overview before upgrading; it cannot remain stuck at the lower resolution. Core six-image readiness, existing pins, routes, selection and camera behavior remain intact. Preflight means readable local dimensions, **not native draw acknowledgement**. Resource estimates are not measured GPU memory or frame-rate guarantees.

## Reproduction

From this worktree with existing Python/Pillow/Shapely/NumPy tools:

```sh
python frontend/apps/native/src/features/map/regional-vector/generator/regional_art_master.py
python frontend/apps/native/src/features/map/regional-vector/generator/regional_art_pages.py
python -m unittest discover -s frontend/apps/native/src/features/map/regional-vector/generator
pnpm run native:typecheck
pnpm run map:native:test
```

The audits verify original painted-image placement, reproducible bytes, provenance/dimensions, actual encoded budget, crop/LOD extent coverage, Mercator shared edges and focus provenance, shared-master sampling and transparent padding. Native tests exercise viewport-wide selection, transition union, serial/retired measurements, latest-demand coalescing, failure downgrade, layer ordering and unchanged zoom session identity. Actual rendering is checked during development separately from automated assertions.
