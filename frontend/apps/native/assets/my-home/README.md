# Complete my-home avatar assets

24 catalog items remain: 12 colors, 3 pajamas, 6 furniture items and 3 themes.
The 48 body/outfit pairs select 48 complete portraits, each at 512px and 1024px.
**Owner accepted the 48 avatars and home artwork on 2026-10-01. W1 does not activate an app screen.**
The acceptance reference and reviewed source commit are in `provenance.json`.
`runtimeReady` means the static artwork is accepted, not that W5 is implemented.

- `manifest.json`: item thumbnails, exactly 48 pair-to-portrait mappings, density
  file hashes, fixed room slots and room draw order. Every avatar has one image;
  there are no body/ear/neck/clothing overlays or runtime color masks.
- `runtime/` and `thumbnails/`: the only imported payload. Avatars use WebP RGB
  quality95 and lossless alpha. Rooms/furniture use existing lossless WebP at
  1024×768/2048×1536, and item thumbnails are separate lossless 128px files.
- `provenance.json`: source nodes/hashes, full portrait authoring lineage,
  encoder settings, density hashes and actual total bytes. Owner-supplied Figma
  references are not independent third-party rights clearance.
- `authoring/complete-masters/`: four coherent **whole** Figma reference portraits
  normalized without separating ears, necks, bodies or clothing. The three worn
  portraits come from the right panel of the original Figma reference, not the
  rejected cutout composites. Source hashes and normalization are recorded.
- `authoring/complete-avatars/`: 48 complete PNG masters with fixed color/pattern
  identities. Authoring-only RGB treatment preserves the whole portrait's alpha,
  face, garment and contour. No authoring mask is imported by the app.
- `review/`: gallery that directly opens actual runtime 512px/1024px images,
  twelve full-size contact sheets and six room previews. Contact sheets/indexes
  are QA, not runtime inputs or physical-device performance evidence.
- Other `authoring/`/`draft/` references are historical and not active runtime art.
  Rejected layered attempts are preserved in Git history, not current acceptance.

## W5 handoff

`resolveMyHomeScene` validates the full selection and maps it to exactly one
complete avatar plus the ordered room furniture. A missing or mismatched pair
throws; it never silently substitutes another color/outfit. `bundle-assets.ts`
uses literal Metro requires, including automatic discovery of `@2x` files.
`getMyHomeAssetCacheKey` includes asset ID, density and file hash, without account
identity. Unowned previews remain separate from server-owned Save validation.

W5 owns expo-image, current+next-one loading, stale generation rejection, atomic
replacement, fallback, whole-image bounce, private-state cleanup and real-device
performance. W1's pure resolver has no loading/networking/cache/Save side effect.

## Reproduce

Use the pinned `authoring-tools/requirements.txt` in an isolated Python environment.
Optional master reproduction uses the hash-pinned original inputs from
`authoring/complete-masters/index.json`:

```sh
python authoring-tools/prepare-complete-masters.py INPUT_DIR ASSET_ROOT
python authoring-tools/prepare-complete-avatars.py ASSET_ROOT
python authoring-tools/build-candidate.py ASSET_ROOT CANDIDATE_DIR
```

The first step extracts only each whole portrait and normalizes its canvas. The
second changes color/pattern RGB during authoring without touching geometric
alpha. The third reads complete PNGs and creates 96 avatar density exports, keeps
the room assets and builds 24 item thumbnails. Candidate and source directories
must differ; inspect the candidate before replacing the exact runtime inventory.
Every new candidate starts awaiting visual acceptance; previous acceptance is
never copied automatically to regenerated artwork.

After installing the candidate's manifest/provenance/runtime/thumbnails:

```sh
node authoring-tools/export-review.mjs
python authoring-tools/make-review.py
python authoring-tools/validate.py
```

Contact-sheet and room labels use the bundled Native font
`../fonts/KakaoOTFRegular.otf`, resolved relative to the script. No operating-system
font installation is required, including when using a separate asset root.

The exporter consumes the production resolver and independent launch fixture.
The gallery uses the bundle files directly; it does not reassemble characters or
re-encode QA avatar copies. The validator checks every file, density/hash, decoded
alpha against the full PNG source, encoding, 25MiB budget and all 48 mappings.
Native tests cover strict lookup, missing/mismatched pairs, cache identity, retired
items/fields and fixed room slots. These checks do not replace Main's full-size
visual inspection, owner acceptance or W5 device measurements.
