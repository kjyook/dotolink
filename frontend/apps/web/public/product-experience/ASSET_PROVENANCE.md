# Product experience asset provenance

Exported through the Figma MCP from file `public-design`, page `04 Native Screens`, for the approved Web product experience Work.

- Login (`v1_로그인 · DotoLink`, nodes `2143:8478`, `2147:8603`, `2145:10404`): `login/dotolink-acorn.png` (`727852d4…`), `collage-background.svg` (`e5b9f288…`), `cafe.png` (`a91596a3…`), `restaurant.png` (`d2f5fa67…`), `kakao.svg` (`764c925b…`).
- Detail (`v3_장소 카드 상세 · Clean & Sources`, `v3_장소 카드 상세 · Interactive Preview`, nodes `2104:7442`, `2117:8275`): `detail/*.svg`; SHA-256 values are preserved in Git and can be regenerated with `shasum -a 256`.
- My page (`v1_마이페이지 · Tutorial & Logout`, nodes `2174:9056`, `2176:9092`): `my-page/dotolink-acorn.png` (`727852d4…`), `play.svg` (`46f945af…`), `chevron.svg` (`4501468f…`), `logout.svg` (`d32812c3…`), `row-chevron.svg` (`a0b7b5cc…`).

The Web tutorial assets under `public/share-tutorial/` are byte-for-byte copies of the current Native tutorial assets and retain the Native provenance manifests beside their files.

Detail correction: `detail/*.svg` were re-exported as SVG strings from the Clean screen instances on 2026-09-12, including selected heart `2162:8653` and the footer action instances `2166:8988`, `2166:8993` to retain their original colors.

The detail, login, and My page screens use the existing Kakao font foundation. The two login photos retain their Figma crops at 640×480, which is four times their maximum rendered width.
