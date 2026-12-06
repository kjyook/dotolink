# Acorn playground sticker provenance

Source: Figma file `public-design`, page `6637:2` playground asset board (`6661:944` and the
`st-*` cut frames beside it). Each PNG is the frame's transparent source fill exported through the Figma
MCP `download_assets` raw image and downscaled with `sips -Z` (aspect kept, alpha kept). No runtime
generation and no remote URL; the squirrel reuses the bundled app art (`assets/app-launch/squirrel.png`)
and the backdrop reuses `assets/coming-soon/village-background.png`.

| File | Figma node | Frame | Max edge (px) | Bytes | SHA-256 |
| --- | --- | --- | --- | --- | --- |
| `ticket.png` | `6673:982` | st-ticket-cut | 240 | 52467 | `9c5da749bc02119390014947b726e625e620492172bd55ff394161ed4e579ec5` |
| `ten.png` | `6677:980` | st-ten-cut | 240 | 77941 | `8ef232ad68026070354de931ec78fb6c22a7323d34663c54b875a37cd42553c6` |
| `cups.png` | `6673:984` | st-cups-cut | 240 | 45508 | `d1db60f951894237175e8e4f66c05d4d123fd48f548fe95e3c978a8b3c8f8909` |
| `trophy.png` | `6677:981` | st-trophy-cut | 240 | 55010 | `327b0e0b7afe4e4375d54a1dfd6060c663cd85186bc15f880008df78883028b1` |
| `tile.png` | `6677:982` | st-tile-cut | 144 | 20016 | `f7d4d885914c60d6e772e1c8db3ef4c3b0882877b65e123e54e43f2845c5d8e4` |
| `acorn-brown.png` | `6673:986` | st-acorn-0 | 128 | 17216 | `591b724faf426e8a8923464c8a1bce14a692a207663e744a1e7155ed0b8a1fe5` |
| `acorn-golden.png` | `6673:987` | st-acorn-1 | 128 | 20833 | `03773e0db6ef4246e49e23167dcb83c850035d2d3d7435596d021ba32e859805` |
| `acorn-green.png` | `6673:988` | st-acorn-2 | 128 | 19139 | `0d268ff3f6b9c462d1d1b8ab4cb280c48c280bd6e3c5776dbb6f076311385d93` |
| `tier-sprout.png` | `6679:1298` | tier sprite (badge 1 of 6, recut) | 160 | 34910 | `626182c8b56b3cb17457c59940d289c46790ed7b7d1f9bdae6bad35146b0513e` |
| `tier-leaf.png` | `6679:1298` | tier sprite (badge 2 of 6, recut) | 160 | 35138 | `f060747ed8dc33a97c1e47303aa6ccdb7204613a20d8526259b327e0a54ebc7a` |
| `tier-branch.png` | `6679:1298` | tier sprite (badge 3 of 6, recut) | 160 | 39572 | `02b97f75dee0d3b60075fc2d627be8e87f0165d21ad60543e26869357218019d` |
| `tier-acorn.png` | `6679:1298` | tier sprite (badge 4 of 6, recut) | 160 | 36964 | `1835f5a34186f9d6bc7999d17eeb3f0b264ae28ed1ed9dc5cf2d97935541a210` |
| `tier-golden-acorn.png` | `6679:1298` | tier sprite (badge 5 of 6, recut) | 160 | 39263 | `85808944d74f94a662c7ad9621b8f0f15586bbfd467d22b3c2535913bbffdf81` |
| `tier-oak.png` | `6679:1298` | tier sprite (badge 6 of 6, recut) | 160 | 39737 | `db8fe3ad23fafdf3d6ddeaeb0cde3b704ee1d6a4d7d64c14c0d6a45b984c8c59` |
| `dealer.png` | `6668:971` | G4 다람쥐 · 딜러 (fill) | 280 | 86806 | `f5700c12c9874cd853246ca029a67adb0af6dfd8939508d18ffeb180dd7bb336` |
| `back.svg` | `6666:961` | G1 back button | 44×47 | 1123 | `621dbdf5df90dce6db18df2872fa743556b4e2454680e96299df32b0bbd09d65` |
| `gloss.svg` | `6666:985` | bubble button gloss ellipse | 12×7 | 260 | `405babff1902eecfb94d70d07f92e61af11d9c8cd7ec1cdb083090f465ce88b0` |
| `gloss-large.svg` | `6668:994` | 홀/짝 pick gloss ellipse | 18×10 | 258 | `3e8591f11e76b8c8d6e12d7b69ac968e6374bcf40997ca1e8a0198f317dbd6e2` |
| `cup-shadow.svg` | `6668:969` | G4 cup shadow ellipse | 250×70 | 268 | `3d9db2a813d3a87d315c638e4784ace83a2361fbbf90b6e7405680bf9e8f8928` |

Tier badges are recut from the opaque sprite `6679:1298` (border-connected white made transparent, one
connected badge per file, `sips -Z 160`); the `st-tier-*` frame crops clipped neighbouring badges.

The last five rows come from `get_design_context` asset exports (SVGs byte-for-byte; the dealer PNG
downscaled with `sips -Z 280`).

Total: 622,429 bytes (R23 budget 4 MiB). `assets.test.ts` pins every size and hash and the budget.
