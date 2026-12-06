# Dotolink regional vector materials

Native-local pilot. **No whole-map images, raster tiles, atlas, geometry replacement or asset HTTP requests.** Existing MapTiler geometry remains authoritative. Eight 256×256 PNGs supply material and canopy images to MapLibre style layers. The original four v1 image bytes are preserved; the optional Seoul Forest profile adds four.

## Provenance

- `source/seongsu-input.json`: normalized public OpenStreetMap snapshot (2026-09-30). Geometry, public feature IDs/versions and minimum classification only. Complete multipolygon holes retained; incomplete or invalid features omitted. `source/provenance.json` records original acquisition hashes and bounds. No MapTiler payload is included.
- `seongsu-details.json`: derived roof insets, clipped ridge lines and deterministic canopy points. © OpenStreetMap contributors; [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/), [copyright](https://www.openstreetmap.org/copyright). The normalized input and derived database are distributed under ODbL 1.0. Provider data may differ; the pack is illustrative detail, not a survey or provider geometry replacement.
- `detail-manifest.json`: exact snapshot/generator/runtime hashes and budgets. Generator uses metric geometry, a fixed world grid and SHA-256 seeds; no camera seed or random runtime placement.
- `image-manifest.json`: exact PNG hashes and dimensions. New images generated using built-in OpenAI image_gen, then reduced to 256×256 for the bundle with alpha preserved. Illustrations are independent of the OSM database.

## Regeneration and automatic audit

With Python 3 and Shapely **2.1.2** available (offline developer tooling; no application dependency):

```sh
python3 -B frontend/apps/native/src/features/map/regional-vector/generator/generate.py
python3 -B frontend/apps/native/src/features/map/regional-vector/generator/test_geometry.py
python3 -B frontend/apps/native/src/features/map/regional-vector/generator/forest.py
python3 -B frontend/apps/native/src/features/map/regional-vector/generator/test_forest.py
pnpm exec vitest run --project native frontend/apps/native/src/features/map/regional-vector
```

The audit checks every roof/canopy against source geometry, courtyard holes and buffered road/building/water exclusions; generation must reproduce identical runtime bytes. Native tests bind the snapshot, generator and PNG hashes and enforce resource/viewport limits. These checks do not prove alignment with live MapTiler tiles or real-device performance.

## Image prompts (built-in image_gen)

- Paper: seamless, even cream `#F2E3C8` paper/plaster, extremely fine low-contrast grain; no objects, borders, gradients or text.
- Water: seamless muted sage teal `#9DBFB5`, subtle fine horizontal ripples, matte hand-painted surface; no foam, fish, leaves or objects.
- Roof: seamless warm cream plaster `#D8C8AA`, quiet fine brush grain and almost invisible seam lines; no perspective, roof silhouette, bricks or large tiles.
- Tree: isolated top-down canopy on actual transparent background, muted `#8A9860`/`#657D68`, textured clustered lobes, internal shading, no trunk, ground, face, text or external cast shadow.

All prompts requested 256×256, a quiet warm illustrated map and no toy/glossy treatment. The resulting images were inspected and packaged at the requested dimensions.

## Seoul Forest v2

`seoul-forest-details-v2.json` and its manifest use the same pinned normalized OSM snapshot. Continuous lawn material is clipped to the semantic green area and rendered below roads/water/buildings. Organic tonal groves and plant crowns additionally exclude buffered roads, footways, buildings and water. Small crowns fit narrow planting areas without crossing these exclusions. A fixed public close-up near the park's northern entrance reserves planting density before the remaining bundle budget is distributed across the focus. This is illustrative planting, not surveyed tree placement.

Decorative hip-roof planes, ridge/hip lines and longitudinal seams are generated inside the existing roof insets for the 60 closest buildings to the first Seoul Forest close-up. Concave shapes are split into bounded axis-aligned blocks before clipping; holes remain empty. Fixed world lighting gives each face its tone. This is the user-requested C-forest-story illustration, not observed roof type, material or equipment. Whole building groups are selected, coverage-checked and omitted atomically. Provider coverage still rejects unmatched geometry. Water bands remain inside the pinned shoreline and matching provider water. The runtime only selects and validates these bundled shapes; it does not clip or generate them on camera events.

`forest-image-manifest-v2.json` records exact final PNG hashes, dimensions and bytes. The v1 canopy remains available outside the focus; the close-up uses the two inked canopies and shrub for a consistent illustration style. The final four images were generated with built-in `image_gen` using Figma **04 Native Screens / c-forest-story · 지도 후보** as an art reference, then reduced to 256×256 with alpha retained. The complete reference scene is not bundled.

Final prompt set:

- Light canopy: one isolated tree matching the reference's inked moss/sage lobes, pale upper-left light, dark teal lower-right shade, subtle paper grain, transparent padding, no ground or extra objects.
- Dark canopy: the same illustration and lighting, deeper olive/teal crown, irregular broad lobes, transparent background, no rotation or scene.
- Shrub: one compact low shrub in the same inked gouache style, moss/sage leaves and fixed upper-left lighting, transparent padding, no ground or extra objects.
- Grass: seamless muted `#A6AE78` gouache lawn, fine grain, small two-stroke grass tufts and pale flecks; no trees, paths, border, leaf carpet or text.

Generation outputs (local image-generation basenames): `exec-5a0d86b6-a77f-4c0f-9269-bb2b8c59c2c8.png`, `exec-0de3a5bf-1aa3-4ec6-8769-343983930993.png`, `exec-5d744626-d0b3-4426-916f-13e3cb2839e1.png`, `exec-dd1aa2e5-6666-4446-923e-872aca99e063.png`. Production imports refer only to the packaged local files named by the manifest.
