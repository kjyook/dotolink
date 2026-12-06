# DotoLink app-icon provenance

## Selection and authorization

- Selected concept: `C1 · Text Below`, selected by the DotoLink product owner on 2026-09-09.
- Directional reference: owner-provided 1254x1254 opaque PNG,
  SHA-256 `20d036e0bcd9dd18391b0d40e35be4d854eaa34ad37bc32b87ace9070a8c4992`.
  It established the squirrel, oversized acorn location pin, heart, warm painted treatment, and
  visible `DotoLink` service name. It is reference-only and is not shipped.
- Selected source: the `C1` image-generation output created specifically for DotoLink during the
  owner-reviewed prototype session; 1254x1254 opaque PNG, SHA-256
  `8a681fd97a8d819ee1aaa7a3239c667f95d7ce3b7f30895ce623d7723a58511a`.
- Authorization/license: the product owner explicitly selected C1 and authorized it for DotoLink
  launcher, repository, and in-product tutorial use. No third-party logo, screenshot, map data,
  real-place content, or user payload is embedded, and no separate third-party license applies.
- Intended identity: a smiling squirrel holding an oversized acorn-shaped location pin with a
  heart, teal accents, and the exact service wordmark `DotoLink` below.

## Repository assets

| Asset | Intended use | Format and dimensions | Alpha | SHA-256 |
| --- | --- | --- | --- | --- |
| `../icon.png` | iOS and top-level launcher icon | PNG, 1024x1024, sRGB | Opaque | `8cfe4daff565f2ba31e36a4b3d9651013f8537faf1f6a0cee8ee1be62004378b` |
| `../android-icon-foreground.png` | Android adaptive full-color foreground within the safe zone | PNG, 512x512, sRGB | Opaque | `bbeb4dc84305b49ed5a5fb4341bc2ac08a8cb890276f13989ebd5ea3c1e42e6b` |
| `../android-icon-background.png` | Android adaptive edge-matched background | PNG, 512x512, sRGB | Opaque | `75f7eebc4dad28814207f843660860b75cc4bf71a8d5f429752803d708a988bb` |
| `c1-branded-master.png` | Reusable repository-owned tutorial master | PNG, 1024x1024, sRGB | Opaque | `8cfe4daff565f2ba31e36a4b3d9651013f8537faf1f6a0cee8ee1be62004378b` |
| `c1-logo-lockup.png` | Reusable DotoLink icon/wordmark lockup | PNG, 1024x1024, sRGB | Opaque | `8cfe4daff565f2ba31e36a4b3d9651013f8537faf1f6a0cee8ee1be62004378b` |

The selected source was resized/cropped deterministically during the prototype session. The three
1024px derivatives use a 256-color PNG palette to preserve the approved visual while keeping each
Git blob within the repository harness scanner's supported size. The adaptive foreground centers a
408x408 derivative inside the 512x512 layer. Its identity-critical pixels have a measured maximum
radius of 152.02px, leaving 4.42px inside the 156.44px Android 66dp safe-zone radius, so the complete
squirrel, acorn pin, teal accents, and `DotoLink` wordmark remain visible under the supported circle
and squircle masks. The background uses the C1 edge color `#FDEEB9`. No failed draft or temporary
screenshot is included.

Android's optional monochrome themed icon is intentionally not configured. C1 depends on its
full-color painted character, acorn pin, and wordmark, so a single-color derivative is not an
approved representation. The pre-existing monochrome PNG remains byte-identical and unreferenced
as inert compatibility material.
