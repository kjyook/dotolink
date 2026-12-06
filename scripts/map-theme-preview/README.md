# Map theme candidate preview

이 authoring-only harness는 Shared의 canonical
`user-approved-map-theme-v2.json`과 manifest에 열거된 repository-owned PNG만 읽어
승인된 `T/T5/R3/S3` 단일 recipe를 synthetic geometry로 actual browser에 렌더링합니다.
탐색용 switcher와 다른 tile/road/station variant는 포함하지 않습니다. Web production
route나 renderer correctness 증거가 아니며 provider key, provider request와 non-loopback
network를 사용하지 않습니다.
고정 fixture는 z8·z13의 저·중배율과 z15.7·z16.95·z18의 고배율을 함께
캡처해 계층별 minzoom 전환을 한 장에서 비교합니다. S3 지하철역은 같은 symbol
placement 안에서 아이콘과 `name:ko` 우선 역명을 함께 표시하며, fixture의
`성수역` label로 배치·halo·zoom 크기를 확인합니다.
물 테두리는 canonical `offsetStops`를 MapLibre의 양수 polygon inset과 같은 CSS pixel
단위로 보간하며, 각 zoom canvas와 smoke 결과에 적용값을 witness로 기록합니다.
도로·보행로·지하철 선로의 `line-pattern`은 화면 좌표에 고정하지 않고 MapLibre와 같은
line-distance/tangent/normal 좌표계로 투영합니다. 꺾인 선에서도 누적 진행거리를 이어
pattern phase를 유지하며 square pattern의 한 repeat가 현재 line width에 맞춰집니다.
역명은 OS font fallback에 의존하지 않습니다. Candidate가 지정한 family로 official
Google Fonts `Noto Sans KR` 700의 `성수역` WOFF2 subset을 loopback에서 명시적으로
로드하고, 3,900-byte/SHA-256 witness가 맞지 않거나 font load가 실패하면 preview 전체를
Fail로 닫습니다. 출처와 SIL OFL 1.1은
[`assets/noto-sans-kr-bold-seongsu.LICENSE.md`](./assets/noto-sans-kr-bold-seongsu.LICENSE.md)에
보존합니다.

```bash
node scripts/map-theme-preview/server.mjs
node scripts/map-theme-preview/browser-smoke.mjs
node --test scripts/map-theme-preview/browser-smoke.test.mjs
```

Server는 `127.0.0.1`의 ephemeral port에만 bind하고, browser smoke는 모든
request 시도를 먼저 기록한 뒤 non-loopback request를 차단하고 그 관측 목록이 비었는지
검증합니다. 생성 HTML과 capture는 repository 밖의 platform temporary path에만 둡니다.
Capture는 lexical path뿐 아니라 가장 가까운 existing ancestor와 최종 parent의 physical
path를 확인하고, symlink output을 거부한 뒤 `O_NOFOLLOW`로 기록합니다.
