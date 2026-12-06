# ADR 0017: Static Web Direct Backend Routing

## Status

Accepted

## Date

2026-09-01

## Context

PinPop Web은 현재 Next.js App Router를 화면 framework뿐 아니라 production request-time runtime으로도 사용한다. Auth rewrite, Kakao callback, anonymous Place Resolution, Saved Place save/list와 Native fallback Route Handler가 browser-visible same-origin request를 Backend로 중계하고 일부 transport guard를 적용한다. 그러나 OAuth provider wire, session, cookie, CSRF, principal, authorization, API validation과 private data의 authority는 이미 Backend에 있다. 현재 Next 계층은 화면별 aggregation이나 별도 credential vault보다 same-origin reverse proxy와 중복 transport guard에 가깝고, 이를 위해 Web container와 request-time Node runtime을 별도로 운영해야 한다.

Web을 object storage와 CDN에서 제공하는 static artifact로 전환하더라도 ADR 0010의 host-only cookie, relative API path와 credentialed CORS-off 경계는 유지해야 한다. Browser가 Backend의 absolute origin을 직접 알거나 cross-origin credentialed request를 사용하게 하면 build artifact가 environment-specific Backend origin에 결속되고 auth trust boundary가 달라진다. 따라서 Next runtime을 제거하는 결정은 same-origin network boundary를 제거하는 결정이 아니라, 그 boundary의 routing 책임을 production trusted edge로 옮기는 결정이다.

Native verified-link fallback도 request-time Route Handler 없이 제공해야 한다. Fallback document는 fragment를 읽지 않는 static content일 수 있지만, 기존 privacy contract의 status, content type와 cache·referrer·script 차단 header는 실제 production response에서도 보존되어야 한다. Source/static-serving contract와 production edge enforcement를 구분하지 않으면 static build 성공을 배포 완료로 오해할 수 있다.

이 ADR은 Approved `static-web-direct-backend-contract`이 확정한 공통 구조 결정을 기록한다. Endpoint별 method, status, body, cookie, deadline, byte cap, outcome, privacy와 verification의 exact operational contract는 해당 spec이 source of truth이며, 이 문서는 그 값을 일반 API 계약으로 복제하지 않는다. Cloudflare, S3, Backend runtime과 external rollout의 실제 구성은 후속 `production-static-web-edge-deployment` spec이 소유한다.

## Decision

### Production에서 Next.js는 build-time Web framework로만 사용한다

- Next.js는 deterministic static export를 생성하는 build-time framework로 유지한다.
- Production Web은 HTML, JavaScript, CSS, font/image와 static metadata만 제공하고 request-time Next server, Route Handler, rewrite, middleware, Server Action, Web ECS/container runtime 또는 application BFF를 두지 않는다.
- Browser API client, feature state와 UI는 ADR 0007의 `src/app/**`, `src/features/<slug>/**`, public entry와 단방향 dependency 경계를 그대로 따른다. Static 전환을 이유로 feature request logic을 app root나 shared presentation layer로 이동하지 않는다.
- 실제 screen-specific aggregation, server-only UI projection 또는 별도 credential mediation이 새로 필요해지면 요구사항과 trust boundary를 승인한 successor contract 없이 generic Web BFF를 다시 추가하지 않는다.

### Same-origin routing은 trusted edge가, API authority는 Backend가 소유한다

- Browser-visible API target은 모든 환경에서 exact relative same-origin `/api/v1/**`다. Browser source, bundle, HTML, runtime configuration, source map과 retained log에 Backend hostname이나 absolute origin을 넣지 않는다. 아래 exact 개발 서버 config의 고정 upstream은 browser에 배포하는 설정이 아니다.
- Production trusted edge는 browser-visible origin의 `/api/v1/**`를 Backend origin으로 route하고 static entry와 asset을 static origin으로 route한다. 이 path/origin routing은 infrastructure responsibility이며 request/response business schema를 변환하는 application BFF가 아니다.
- Backend는 OAuth provider wire, login attempt와 callback, access/refresh/session-bound CSRF cookie, principal, Origin/Fetch Metadata/CSRF validation, authorization, request/body/query cap, strict parsing, idempotency, API status/body와 private-data observation의 terminal authority다.
- Trusted edge와 static origin은 Kakao 또는 PinPop access/refresh credential을 저장·재구성하거나 user ID를 principal로 발명하지 않는다. Credentialed CORS는 disabled이고 browser absolute/cross-origin API fallback을 두지 않는다.
- Cache key, API bypass prevention, origin access, WAF/rate limit, security header, log redaction, timeout, DNS/TLS와 Backend ingress의 exact production rule은 후속 deployment spec에서 승인·검증한다. 이 ADR은 특정 Cloudflare Rule, Worker, S3 bucket 또는 Backend deployment가 존재한다고 주장하지 않는다.

### 기존 개발 서버의 한정된 로컬 전달

- Approved `native-local-kakao-login-e2e`은 exact `next.config.ts`의 `PHASE_DEVELOPMENT_SERVER`에만 `/api/v1/:path*` → `http://127.0.0.1:8080/api/v1/:path*` rewrite를 허용한다. 이 phase에서만 static export를 생략하고 다른 phase에는 기존 export와 rewrite 부재를 유지한다.
- 별도 mode/upstream flag, BFF, Route Handler와 production serving dependency는 추가하지 않는다. Callback query와 Backend의 303/Location을 전달하며 Backend가 credential·CSRF·OAuth의 주체다.
- 개발 서버는 `logging: false`와 고정 upstream proxy 오류의 URL-free 진단으로 raw callback/code/state/ticket 출력·보존을 방지한다. Source audit 예외는 exact config에만 적용하고 production config/route manifest 및 emitted artifact의 금지는 유지한다.

### Native fallback privacy policy를 source에서 edge까지 보존한다

- `/auth/kakao/native`는 script, analytics와 framework hydration이 없고 URL fragment를 읽거나 표시·전송·기록하지 않는 static fallback document다.
- Source/static-serving contract와 production response는 exact `200`, `Content-Type: text/html; charset=utf-8`, `Cache-Control: no-store`, `Pragma: no-cache`, `Referrer-Policy: no-referrer`, `Content-Security-Policy: default-src 'none'`를 보존한다.
- Repository의 ephemeral loopback same-origin edge emulator는 source/static artifact에 이 policy를 적용해 검증할 수 있지만 production dependency나 external delivery evidence가 아니다.
- Future trusted edge는 static origin metadata 또는 edge policy 중 후속 spec이 승인한 mechanism으로 exact response parity를 집행해야 한다. Production delivery에서 parity가 검증되기 전에는 static fallback과 auth release를 완료로 간주하지 않는다.

### 기존 authority와 transport successor 범위를 좁게 유지한다

- ADR 0007의 frontend feature/presentation ownership과 ADR 0010의 Backend-only OAuth/session authority, opaque credential, host-only cookie, relative same-origin API와 CORS-off 결정은 변경하지 않는다.
- ADR 0010이 선택한 same-origin reverse-proxy network boundary는 유지하되, 그 production implementation을 request-time Next runtime에서 trusted-edge path/origin routing으로 대체한다.
- Reviewed `kakao-oauth-session-lifecycle`, `place-candidate-selection-screen`, `saved-place-card-save-client`와 `saved-place-card-library-list-client`의 Next rewrite/Route Handler 조항은 Approved `static-web-direct-backend-contract`가 transport implementation에 한해서만 successor로 대체한다.
- 선행 contract의 identity, session, cookie/CSRF, Native handoff, idempotency, deadline/body cap, UI state, privacy, observation과 failure 의미는 유지한다. Public API method/path와 Shared wire를 이 ADR에서 재설계하지 않는다.

### Source merge, production rollout과 rollback을 분리한다

- 이 결정의 source work는 repository file, deterministic fixture와 ephemeral loopback만 변경·실행한다. Cloudflare, S3, DNS/TLS, WAF, AWS runtime, Kakao Console, production secret 또는 shared environment를 변경하지 않는다.
- Local development와 test는 loopback-only ephemeral same-origin emulator로 static artifact와 Backend test double을 한 visible origin에 조합할 수 있다. Emulator는 arbitrary upstream/method proxy, non-loopback origin, credentialed CORS와 persistent state를 제공하지 않는다.
- Static source contract가 Reviewed되더라도 production release에는 별도 Approved `production-static-web-edge-deployment` contract, exact routing/header/cache/security/observability/rollback verification과 필요한 human-approved execution record가 필요하다.
- Production edge 전환 전 source rollback은 이 feature의 source work를 dependency 역순으로 revert해 prior Next runtime을 복구한다. External edge 전환 뒤 rollback은 downstream execution record의 exact command와 검증을 따르며 browser cross-origin fallback으로 우회하지 않는다.

### 배제한 대안

- **기존 Next Web BFF 유지**: Same-origin routing은 제공하지만 Backend가 이미 소유한 auth/API authority와 transport guard를 중복하고 Web container, Node runtime과 추가 request hop을 계속 운영해야 한다. 현재 요구에는 화면별 aggregation이나 독립 credential vault가 없어 static Web과 trusted-edge routing을 선택했다.
- **Browser가 Backend absolute origin을 직접 호출**: Edge routing은 단순해지지만 Backend origin이 build artifact에 노출되고 host-only cookie/same-origin CSRF 경계 대신 credentialed CORS를 열어야 한다. ADR 0010의 same-origin/CORS-off 경계를 우선한다.
- **Cloudflare Worker를 generic application BFF로 사용**: Server-side transformation을 다시 만들 수 있지만 authority가 Backend와 edge에 분산되고 새 runtime contract가 생긴다. Edge는 routing/security만 소유하고 실제 BFF 요구가 생길 때 별도 successor contract에서 판단한다.
- **Source spec에서 production edge까지 함께 변경**: 한 번에 전환할 수 있지만 source verification과 external network/deploy mutation의 승인·rollback 경계가 섞인다. Repository source contract와 downstream high-risk deployment/execution을 분리한다.

## Consequences

- Web release artifact와 production serving path에서 request-time Next runtime과 Web container가 사라져 build/serve 책임이 단순해지고 application proxy hop이 줄어든다.
- Same-origin `/api/v1/**`는 유지되므로 Web cookie/CSRF와 Backend authority를 cross-origin credential flow로 재설계하지 않는다. 대신 trusted edge가 static/API origin을 정확히 분리하지 못하면 API availability와 auth callback이 함께 실패할 수 있다.
- Backend와 future edge가 기존 Next transport guard를 명시적으로 인수해야 하며, callback credential/privacy, anonymous request credential rejection, response cap/outcome과 fallback header parity가 검증되지 않으면 source build 성공과 무관하게 release가 차단된다.
- Static origin만으로는 production이 완성되지 않는다. Origin access, cache/error behavior, security header, WAF/rate limit, log redaction, DNS/TLS, Backend runtime, legal/detail gate와 rollback은 후속 deployment contract의 필수 입력이 된다.
- Local loopback emulator는 deterministic same-origin integration evidence를 제공하지만 Cloudflare/S3의 실제 behavior, production availability 또는 external delivery를 증명하지 않는다.
- 향후 SSR, server-only personalization, multiple Backend aggregation 또는 client-specific credential mediation이 실제 요구되면 편의상 Next/Worker BFF부터 추가하지 않고 Approved successor contract와 필요하면 superseding ADR로 이 결정을 재검토한다.
