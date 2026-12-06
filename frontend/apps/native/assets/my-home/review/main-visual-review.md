# Main visual inspection — complete portraits

Owner visual acceptance: **Accepted** by `diwoni`, recorded at
`2026-10-01T07:29:06Z`. The owner replied **“응 확정해”** after the gallery and
48-avatar/home confirmation for source `3060db5aa3dc8f946b379fe10f47d8b532379e0b`.
No runtime, thumbnail or master image bytes changed after that confirmation. This records artwork acceptance,
not app activation or physical-device performance evidence.

## Inspected candidate

The candidate follows the complete-image spec merged in develop at
`private-revision`. Main opened all cases 0001–0048 at their
actual 512px export size on light, dark and checker backgrounds, then opened all
48 actual 1024px exports. Inspection covered ears, necklines, hands/sleeves,
hood openings, tails, fur/pattern boundaries, consistent poses and foot alignment.
Six room previews (three themes × two resting choices) were inspected separately.

- 0001–0016: acorn, chestnut, milk-cream and black-sesame, four states each.
- 0017–0032: cookie-patches, honey-butter, strawberry-milk and mint-choco, four each.
- 0033–0048: blueberry, matcha-forest, autumn-maple and starry-night, four each.

The light-background sheets are `contact-001.jpg` through `contact-012.jpg`, with
four unscaled 512px exports per sheet. Additional local inspection boards placed
each avatar twice at 512px (dark/checker), and four unscaled 1024px exports per
board; these were opened at original image detail. The gallery reproduces all
three backgrounds directly from the runtime files and links every 1024px export.
It never rebuilds a character from clothing/body cutouts.

For every 1024px export, Main also compared a 128px source-PNG/WebP crop from the
region with the largest alpha-weighted RGB mean-square difference. All 48 crop
pairs were opened side by side. No visible compression blocking or contour loss
was found; decoded alpha is bit-identical. The maximum per-image worst-region
RGB RMSE was 5.318 on a 0–255 scale. This numeric result supports, not replaces,
the full-image inspection. Automated validation separately compares alpha at
both densities and checks hashes, dimensions, encoding and the payload budget.

Main found no remaining cut ears, exposed repair patches, missing limbs, garment
seams or color spill that block this candidate. The source's subtle garment
texture is preserved. The four poses are normalized whole reference portraits;
head/tail proportions vary slightly with the worn pose. Color identities and
patterns are authored into each whole portrait; pattern shapes are regularized
across poses rather than being pixel copies of the earlier body cutouts. Clothing
stays fixed blue, cream or purple. The owner accepted those art choices with the current gallery.

## Previous rejected artwork

The earlier accessory matrix was rejected for scarf/bag fitting. The subsequent
layered 48-state candidate also failed independent visual review: cases 0036 and
0044 exposed a repaired tail-pattern boundary above the bunny hood. Those layered
runtime assets and their acceptance evidence are superseded. This candidate uses
four coherent original whole portraits; it does not flatten the rejected layer
composites. Main specifically rechecked those two cases at 512px and 1024px and
found continuous tail patterns without the exposed repair. Independent verifier inspection confirmed that these defects were resolved in
the complete-image candidate; the owner subsequently accepted the current art.
Formal Work verifier/reviewer evidence is recorded only in the W1 work item.

## Portable review labels

Contact sheets and the six-room review image now use the Native bundle
`KakaoOTFRegular.otf` instead of a macOS system font. Only review labels were
regenerated; the accepted runtime artwork, thumbnails and masters are unchanged.

## Identity

Inspected at: 2026-10-01T07:14:27.607567+00:00

- `manifest.json` SHA-256: `0a5586ca1afbbc73fd5667170ca3f4cb494aa3ca9f22b7775eede191f9289e68`
- `provenance.json` SHA-256: `b67b6d1bb2c15bb1a650966d6f2d07ce3436083520a99b2f3409fea7cb11dd96`
- `review/cases.json` SHA-256: `96831fe03d7bb255d3bfab2f166fd116cb64402f01f33a16fb6edf1700f61804`
- `review/rendered-index.json` SHA-256: `c04866ba3d5feaff6c1c98ef69fe6813bdfb93df3114059a8c9eb590324ba437`
- `authoring/complete-avatars/index.json` SHA-256: `7017e5124ae108b3134f3c8a5260071fa93463c5e82198c24048bdcbdeae15d1`
