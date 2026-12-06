# Web Surface Rules

## Current Stack

- Next.js 16.2.10 App Router를 build-time에만 사용하는 deterministic static export
- React 19, TypeScript, Tailwind CSS 4
- TanStack Query, Zustand
- Backend-authoritative same-origin host-cookie auth와 `@pinpop/shared/auth` closed contract

Web auth는 NextAuth를 사용하지 않습니다. Backend가 OAuth authorize/callback, session cookie, refresh, CSRF, policy와 withdrawal authority를 소유하고 Web은 static artifact, relative same-origin client transport와 feature state/UI만 소유합니다. Production request-time Next runtime, Route Handler/rewrite와 application BFF는 없습니다. UI 작업용 local `next dev`는 production serving dependency가 아닙니다. Production rollout과 Kakao app enable은 repository source에 없습니다. 개발용 S3/CloudFront·ACM 구현은 `infra/aws-dev/static-web-edge/`의 별도 승인 계약을 따르며 live 실행 상태와 구분합니다.

[ADR 0017](../../decisions/0017-static-web-direct-backend-routing.md)은 static Web과 Backend authority의 base decision이고, [ADR 0018](../../decisions/0018-static-web-detail-v2-routing.md)은 exact relative same-origin `/api/v1/** + /api/v2/**`와 arbitrary `/archive/{cardId}` one-shell routing을 additive하게 정합니다. Reviewed `static-web-direct-backend-contract`은 cache-safe static build와 current loopback serving source contract입니다. Production edge enforcement와 rollout은 별도 Approved deployment contract가 필요합니다.

## Rules

- `src/app/**`는 route/layout 선택, provider, metadata와 feature public entry 조합만 소유합니다. 기능 UI·model·request는 `src/features/<slug>/**`가 소유합니다. `src/components/ui/**`는 app-local 공통 primitive, `src/components/layout/**`는 shell/navigation/layout입니다.
- route와 다른 feature는 feature public entry만 사용하고 다른 feature의 내부 파일을 직접 import하지 않습니다. feature 간 의존은 단방향이며 `import type`을 포함해 순환을 만들지 않습니다. 상세는 ADR 0007을 따릅니다.
- Next.js는 `output: 'export'`로 deployable `out/`을 생성하는 build-time framework입니다. Production serving에 `next start`, Web container/ECS, Route Handler, rewrite, middleware/function, Server Action 또는 generic BFF를 추가하지 않습니다.
- Approved `native-local-kakao-login-e2e`의 로컬 예외는 exact `next.config.ts`의 `PHASE_DEVELOPMENT_SERVER`에서만 `/api/v1/:path*`를 고정 `http://127.0.0.1:8080/api/v1/:path*`로 전달합니다. 개발 phase만 export를 생략하며 mode/upstream flag와 BFF를 추가하지 않습니다. 요청 로그와 proxy 오류의 raw URL은 보존하지 않고 production config·route manifest·emitted output의 금지는 유지합니다.
- Browser API target은 모든 환경에서 exact relative same-origin `/api/v1/**` 또는 `/api/v2/**` descendant이고 feature client adapter가 approved deadline, byte cap, no-store/redirect와 strict response parsing을 소유합니다. Authenticated path는 browser-managed host-only cookie와 existing CSRF만 사용하고 Backend absolute origin, credentialed CORS, arbitrary proxy, manually injected `Authorization`·user ID·provider/PinPop credential value를 browser bundle·runtime config·request에 추가하지 않습니다.
- Web repository는 script·analytics·hydration이 없고 fragment를 읽지 않는 static `/auth/kakao/native` source, one invalid sentinel만 내보내는 `/archive/[cardId]` detail shell과 R7/R18 static-serving policy를 소유합니다. Detail identity는 exported router param이 아니라 browser pathname one-decode와 Shared validation에서만 오며 raw segment로 object/cache key를 만들지 않습니다. Loopback-only ephemeral emulator는 exact status/content type/cache·privacy header, v1/v2 forwarding과 Referer/hop-by-hop removal을 검증하지만 production dependency나 AWS delivery evidence가 아니며, 개발용 CloudFront Function의 local 검증과 AWS native transport의 실제 external delivery는 별도로 검증하며 production rollout 완료로 간주하지 않습니다.
- `saved-place-card-detail`은 Shared public state/presentation/effect contract만 소비해 exact place/address/source projection, bounded PREPARING polling, Auth panel, 대표 키워드 최대3개·중복/ordinary citation/빈 특징 영역 생략(상세 내용 정리 명세), Seoul-day timer와 field-local hours/menu overlay를 렌더링합니다. Figma v3 hero/app bar, source hierarchy, address copy와 원본 보기/길찾기 asset을 Web adapter가 소유합니다. 찜 표시는 exact owner-private `GET /api/v2/saved-place-library/cards/{cardId}/favorite`의 current favorite/revision/strong ETag을 읽은 뒤 기존 PUT 계약을 재사용하고, GET과 PUT 모두 기존 library Auth one-shot recovery와 principal fence를 따릅니다. 방문 횟수는 exact owner-private `GET /api/v1/saved-place-cards/{cardId}/visit-state`를 별도 8초 bounded same-origin read로 소비하고 Shared strict parser, Auth one-shot recovery와 principal fence를 적용합니다. 상세·찜·방문 요청은 독립적으로 settle하며 방문은 `확인 중`·`미확인`·실제 `0/N`을 구분합니다. Archive는 plain same-origin document anchor로 arbitrary detail shell을 열고 detail App Bar Back은 exact `/archive` document navigation을 수행합니다. Detail route는 자체 fixed 원본 보기/길찾기 footer를 소유하므로 global navigation과 그 공간 예약을 렌더링하지 않습니다. Share와 `MORE`는 기존 local notice-only control입니다.
- Kakao 상세 `길찾기`는 Shared cardId-only 내부 action이며 semantic `button type="button"`으로 실행한다. Detail feature와 route/sheet wrapper가 current visible source와 stale callback을 검증하고, app-root Providers의 memory navigation coordinator가 current principal/foreground/pathname 및 one-shot generation을 확인한다. Standalone wrapper는 exact `router.push('/')`로 이동한다. 정상 상세 unmount 뒤 map이 이를 side effect 전에 한 번 소비하고 같은 카드의 새 클릭도 기존 경로를 먼저 정리한 뒤 새 요청을 시작하며 embedded 상세는 같은 map/collection/camera에서 summary로 접힌다. Collection loading/empty/error는 availability authority가 아니고 late fresh terminal collection은 사용자가 다른 선택/clear/exit를 하지 않은 경우에만 summary를 한 번 보완한다. 취소·root/map 종료·Auth/principal/hidden 변경은 intent를 폐기하고 회복·Back/Forward/refresh/direct map entry는 재실행하지 않는다. Browser Back으로 상세에 재진입할 때 identity는 현재 browser pathname의 one-decode validator에서 새로 읽고 invalid exported sentinel을 권위로 사용하지 않는다. 새 query/hash/history.state/sessionStorage/localStorage payload를 추가하지 않으며 기존 disclosure marker와 archive document navigation은 유지한다. USER_CONFIRMED 검색과 원본 보기는 기존 semantic external anchor를 사용하고 ordinary enrichment citation은 화면에서 숨기되 server association은 보존한다. 현재 검증은 fake geolocation/API를 사용하는 Chrome loopback static shell이며 실제 GPS/provider나 production edge 배포 증거가 아니다.
- Root `ProductExperienceGate`만 Auth activation을 소유합니다. 비인증 또는 policy 미완료 상태에서는 login/consent surface만 렌더링하고 product shell, navigation과 map을 만들지 않습니다. Backend SESSION callback의 Web-only `#auth=login-completed`는 verified session recovery를 시작하는 one-shot memory intent이고 인증 증거가 아닙니다. Explicit login completion만 tutorial을 열며 plain session restore/reload는 열지 않습니다.
- Login과 My Page는 승인된 Figma state/asset 구조를 사용합니다. Consent는 기본 미동의이고 current-device logout의 response-unknown은 fresh `/me`, 필요한 단일 refresh recovery와 verified-active session의 idempotent retry 한 번으로만 해결합니다. 결과를 확정하지 못하면 성공 또는 비로그인으로 추정하지 않고 retry 가능한 error view를 유지하며, all-device logout과 withdrawal은 별도 계정 관리 view에 보존합니다.
- Web `share-tutorial`은 Shared의 Native-compatible pure six-stage reducer와 current Native copy/layout 수치를 사용하고, repository-local Native media/icon/result assets만 DOM으로 렌더링합니다. Post-login, My Page와 empty Archive origin은 memory-only이며 종료 경로는 각각 `/`, `/me`, `/archive`입니다. 실제 system share, extraction/save API, provider/network, storage, analytics와 clipboard side effect를 만들지 않습니다.
- 정보 추출 URL sheet는 production relative same-origin request만 실행합니다. `개발 전용 offline fixture` UI와 props/state/options/loader/runtime 분기는 product source에 둘 수 없고 pure deterministic fixture와 exclusion assertion만 test support에 둘 수 있습니다. Confirmed save success만 session/history를 정리하고 `/archive`로 replace하며 failure, unknown, stale completion에서는 이동하지 않습니다.
- Server state는 TanStack Query, 순수 client/UI state는 Zustand를 기본으로 합니다.
- Loading, empty, error, retry의 실제 동작을 확인합니다. Spec-gated 변경은 승인 AC와 함께 정의하고 small 유지보수는 [SDD 분류](../../harness/sdd.md#change-classes)를 따릅니다.
- API request/response type은 활성 spec 또는 shared contract에서 파생합니다.
- Auth request는 shared contract와 Backend의 host-only cookie/Origin/CSRF/Fetch Metadata 경계를 우회하지 않습니다. Web source에서 provider credential, refresh token 또는 Kakao proof를 소유·재구성하지 않습니다.
- Private data와 token을 query key, client log, 공개 화면에 노출하지 않습니다. Auth 관측은 Backend의 closed low-cardinality tuple만 사용하고 URL/query/cookie/credential을 retained evidence에 두지 않습니다.
- UI 변경은 가능한 경우 실제 브라우저에서 확인하고, 미확인 항목은 결과에 남깁니다.

## Verification

```bash
pnpm run web:lint
pnpm run web:typecheck
pnpm run web:build
pnpm run auth:verify
```

`web:build`는 static route inventory, request-time server capability 부재와 forbidden emitted byte를 검사합니다. `auth:verify`는 live Kakao 호출 없이 Shared/Backend/Web/Native의 hostile auth suite와 실제 브라우저 검사를 조합합니다. 두 결과는 production provider, secret, edge/origin enforcement 또는 deployment readiness를 증명하지 않습니다.

## PP-210 후보 선택과 직접 검색

`NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED=true`일 때만 quality endpoint/strict v4 parser를 사용한다. 이 공개 boolean에는 credential을 넣지 않는다. 직접 검색과 proof composition은 same-origin auth/CSRF requester를 통해서만 수행한다. Sheet draft는 명시적 검색·선택·확인 후 후보 행에 반영한다. 취소/입력 변경/사용자·출처 변경은 늦은 응답과 proof를 차단한다. 후보 수 옆에 직접 찾기, 오른쪽에 카카오맵 링크를 배치하며 수동 선택은 장소 변경과 provenance 안내를 제공한다. proof는 memory-only이며 저장 성공 전에는 완료 상태를 표시하지 않는다. 공개 JavaScript 지도 키가 설정되면 기존 앱 DOM에서 공식 Kakao SDK core를 lazy-load한다. SDK는 신뢰된 외부 script이며 앱 DOM/JS와 격리된다고 보장하지 않는다. 앱 코드가 명시적으로 전달하는 값은 좌표·임시 번호뿐이며 이름·주소·proof는 전달하지 않는다. Script 요청은 strict-origin이고 별도 지도 host/iframe/artifact는 없다. 설정 없음/10초 timeout/실패는 목록 fallback이며 지도 이동은 검색하지 않는다. View 종료 시 overlay/listener/observer/DOM을 정리한다.

## Approved Naver neutral successor

[ADR 0035](../../decisions/0035-provider-neutral-place-identity.md)와 Naver spec D3는 browser의 exact relative same-origin `/api/v3/**` descendant를 기존 `/api/v1/**`, `/api/v2/**`에 추가한다. 공개 producer suffix는 map-place-searches, place-searches, place-address-searches, place-selection-proofs, place-candidate-resolutions, saved-place-cards/batch, saved-place-cards/from-map, saved-place-cards/source-information-comparisons와 extraction-jobs·알림 successor다. Web local development rewrite와 loopback도 이 namespace를 동일 Backend로 전달한다. 실제 rewrite/edge 변경은 후속 W2/W3/W4가 소유하며 W1 문서가 deployment 권위가 아니다.

Browser는 기존 host-only cookie/CSRF, Native는 Bearer를 사용한다. 인증·body/query cap·strict decode·rights/epoch·terminal 응답은 Backend가 소유하며 static export/request-time BFF 금지와 private no-store를 유지한다. Shared effectivePlaceProfile은 env를 읽지 않는 순수 정책이며 명시 NAVER_V1만 v3를 선택한다. 구 v1/v2 DTO/proof는 새 Naver 값을 받지 않는다. 외부 API의 401/403은 PinPop refresh/logout 사유가 아니다.
