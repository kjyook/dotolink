# Seoul Forest 200m illustrated pilot

Historical A5 packaging below. A6 runtime now imports `../illustrated-region/`; the current focus view samples a painted master that includes this accepted original at this original extent. These files remain artwork, provenance and regression inputs; the former five-page runtime/zoom behavior below is superseded.

Public center: 127.0405, 37.54675. Extent: 200m × 200m at center latitude in EPSG:3857. The manifest is authoritative for the NW/NE/SE/SW coordinates, crop rectangles, hashes and actual image dimensions.

## Provenance

The pinned normalized OSM snapshot `../source/seongsu-input.json` supplies the geometry guide. `generator/art_guide.py` draws that guide from the snapshot and existing illustrative planting points. OSM-derived geography is © OpenStreetMap contributors, ODbL 1.0; see the parent pack provenance. The style reference is the user-selected C-forest-story illustration from 04 Native Screens. It is not bundled as map imagery.

Built-in image_gen produced `source/artwork.png` on 2026-10-01, output basename `exec-88b3d236-bfce-47a8-9371-1307bef9f9e7.png`. The generated result is **1254×1254**, despite a 2048 request. It is not upscaled. This is artistic geography, not surveyed roof/plant/road pixels; generation can alter internal geometry even though the map corners are fixed.

Prompt: transfer the second reference's warm inked/gouache C-forest-story style onto the first reference's exact geographic guide. Orthographic 90-degree map, preserve footprint shapes, road/path centerlines and widths, edge crops and layout. Terracotta/cinnamon/cocoa tiled hip/gable roofs with fine seams, cream eaves, NW light and SE shade; retain some cream flat roofs with no invented equipment. Replace guide circles with organic moss/sage/teal lobed canopies. Muted textured grass with sparse tufts and white flecks; pale cream stone/earth paths. No new roads/river/buildings, text, pins, UI, legend, footer, people or cars. Square image filling the whole frame. Inputs: local geometry guide and the C reference only; no provider keys, responses or user locations.

## Deterministic packaging

Run `generator/art_pages.py` with Python/Pillow 12.3.0. The overview is reduced to 512². Four 627² detail pages retain every original pixel and reassemble exactly. Geographic edges are derived by dividing the Mercator extent. `test_art_pages.py` verifies byte reproduction, all digests/dimensions, pixel reassembly, shared edges and latitude-adjusted ground size. These checks do not certify generated pixels against real buildings or GPU sampling seams.

Runtime imports only `overview.png`, four `detail-*.png` and `manifest.json`. The artwork/guide under `source/` are development provenance, not runtime assets. Five pages total 3,859,833 encoded bytes and 7,338,640 RGBA bytes (an estimate, not measured GPU memory).

## Native behavior

Explicit 그림지도 mode only. Local URI/dimension preflight after the existing mandatory six-image ACK; 3-second timeout. MLRN ImageSource has no per-source draw ACK, so `mounted` means preflight succeeded and sources were requested, not verified pixels. Raster failure leaves the vector map below intact and uses the session's single explicit retry budget.

Overview fades in from zoom 16.7 to 17.25; four detail pages enter at 18 and reach full opacity at 18.25. Overview stays beneath them to avoid a loading hole. Pages unmount when the viewport leaves the patch, zoom drops below 16.7, mode changes or app backgrounds. Live labels, route, selection and pins remain separate above the artwork. The patch edge is intentionally visible against the surrounding vector map; production extent expansion/tile hosting is outside this prototype.

## Current regional view

The restored regional prototype places this accepted painting into the shared painted master at the original 200m extent. Every LOD then samples that same composition. It no longer substitutes a procedural roof/tree rendering. The original input remains byte-identical; the regional master now includes painted repairs around its four edges. Full internal geographic registration remains a prototype limitation. See `../illustrated-region/README.md`.
