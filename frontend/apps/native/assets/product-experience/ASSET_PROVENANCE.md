# Native product experience asset provenance

Exported from Figma file `public-design`, page `12:5` (`04 Native Screens`), for the approved `native-library-detail-experience-refresh` work.

- Detail (`detail/*.svg`): original vector exports from `v3_장소 카드 상세 · Clean & Sources` and `Interactive Preview` (`2104:7442`, `2117:8275`), including the selected heart `2162:8653` and footer actions `2166:8988`, `2166:8993`. The files are byte-identical to the already exported Web originals. Native renders the same paths through `react-native-svg`; only the caller-provided platform color and requested display size vary.
- Candidate (`candidate/*.png`): byte-identical copies of the active bundled exports used by the `v2_장소 후보 선택 페이지 · UX` section `1989:6017` and local components `1989:6021`. The production screen uses the feature-local byte-identical bundle copies so Metro needs no new transformer or cross-app runtime import.
- Archive: archive screen locators are `1841:3715`, `1847:4254`, `1851:4683`, and `1868:5552`. Shared detail heart/location/more vectors and the existing candidate check/search exports provide the matching reusable geometry; no remote or generated-at-runtime asset is used.
Run `shasum -a 256` over this directory and the corresponding Web/feature files to verify the byte identity. Kakao fonts remain owned by the existing Native font foundation and are not duplicated here.

## Candidate v2 category/compact-row refresh · 2026-09-18

Fresh reference: section `1989:6017`, main frame `1989:6020`, resolved row `1992:6079`, comparison sheet `1997:7455`. Production category artwork is resized from the original Figma image fills of nodes `2797:14509`–`2797:14511` for the 30×30pt layout: 30×30 at 1x, 60×60 at 2x, and 90×90 at 3x. This preserves retina detail without decoding the 500/1254px originals for 30pt icons. The cafe node uses its transparent source fill, removing the opaque inner square from the selected card's white icon well. The images are not redrawn or recolored. The older `candidate/cafe.png` and `food.png` copies above are historical exports.

| Figma node / name | Original source SHA-256 | Bundled assets (1x, 2x, 3x) |
| --- | --- | --- |
| `2797:14509` / 카페 | `360c366172591bf1b8de73f762888847b0b68b285df5cab51d0e022beafda673` | `category-cafe.png`, `category-cafe@2x.png`, `category-cafe@3x.png` |
| `2797:14511` / 음식점 | `d185ac96398ab82d5b53489040f93c0461d80881404d8cef7ed0d0d5e1b45954` | `category-restaurant.png`, `category-restaurant@2x.png`, `category-restaurant@3x.png` |
| `2797:14510` / 팝업 | `b54e1af230e0c00aa161ae50a8654cd1d87d4e67590a5b6393655ce7a18d25f7` | `category-popup.png`, `category-popup@2x.png`, `category-popup@3x.png` |

`candidate-v2-icon.tsx` embeds the exact close, choice-chevron and selection-check SVG exports from the same reference. Native renders them with the existing SVG runtime. All artwork is bundled; no Figma URL or user content is fetched at runtime. Candidate identity, save proof, explicit selection/confirmation, and retry eligibility are unchanged.

## Native UI refresh · 2026-09-16

- Login: fresh design context for `2143:8478`, `2145:10404`, and `2147:8603`. `login/*.png` are the original Figma image exports, not substitute photos. `src/features/auth/login-vectors.ts` embeds the exact exported collage, Kakao, and policy-chevron SVG bytes for offline Native rendering; no new SVG transformer is needed.
- In-app completion banner: `2707:14560` is the current light 98pt card with a semantic success glyph, title, action, time, and dismiss control. `notifications/app-icon.png` from `2729:17452` remains bundled for the older exploration but is no longer rendered by this banner. This is an in-app UI, not a customization of the APNs system banner.
- Notification inbox: `2699:14510` and `2705:14629` are the current compact 68/92pt row references, including `2702:14549` exact check glyph. Live counts, status, time, read state, retry eligibility, and result navigation remain data-driven.

## Login logo and consent alignment · 2026-10-05

The Ready, redirect, cancelled, error and both Consent Figma states now reuse
the common header logo (`3938:24282`) at 126×42. Native login and signup use
`DotoLinkLogo` with the existing local `branding/dotolink-logo.png`: unchanged
2172×724 transparent PNG, SHA-256
`b7250ca5bdd304019d88e7629b5574a6048281baf4e57e1ce994aea0970b3964`.

`login/consent-check.svg` is the unchanged 18×18 Figma export from the checked
Consent screen `2149:8629`, `I2149:8638;2150:8659`. `login-vectors.ts` preserves
its exact bytes for the existing `SvgXml` renderer. The checkbox remains 22×22
with a 6dp radius and neutral outline. The selected fill uses the design's
existing `#38A897` accent; the enabled button uses the existing `#246E62` CTA
token for 6.03:1 contrast with white text, also reflected in the checked Consent
Figma state. The login and signup brand images are accessible as `DotoLink`.
Consent remains opt-in.

## Login share-to-place illustration · 2026-10-23

The owner supplied these four images in this chat for the Native login illustration.
They are bundled byte-for-byte, without image edits or runtime downloads. The
post collage transitions into the three supplied place photos as decorative UI;
it does not execute extraction or create saved places.

- `login/shared-posts.png`: SHA-256 `ad144dcadf4bfd828d8480631aa14ce235bd73f2668ec018027c88036467129d`.
- `login/place-terrace.png`: SHA-256 `f95265c04762aa2fe159dc3b09b129c56c921ad9e38a68b78d9d24de66d3cad2`.
- `login/place-street.png`: SHA-256 `4e503f4ef5f581c64480d6e1ebc8aee5209c6161059ed894fdd33fc3c6e4c0be`.
- `login/place-garden.png`: SHA-256 `7dc97cc79634eddfa472fb8dc59a2151bcffc1769177e930bb4848df523871e0`.
