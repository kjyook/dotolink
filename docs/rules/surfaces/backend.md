# Backend Surface Rules

## Current Stack

- Java 21
- Spring Boot 4.0.7, Gradle wrapper
- Spring Web MVC, Validation, Actuator, Jackson
- Spring Security explicit stateless `SecurityFilterChain`
- Spring JDBC, HikariCP와 PostgreSQL driver
- Spring AMQP, API/Worker profile과 exact auth unlink listener/topology
- Default-off URL extraction, model-inference/place-resolution과 Kakao auth provider adapters
- Test-only ArchUnit과 Testcontainers PostgreSQL/RabbitMQ

Auth V2 schema/Flyway asset, explicit JDBC persistence, transaction, crypto, API/session/login/account application layer, Rabbit unlink delivery와 operations scheduler가 source에 존재합니다. Production PostgreSQL/RabbitMQ/Kakao/secret/origin/native binding과 live enable은 존재하지 않습니다.

## Architecture Authority

- [ADR 0005](../../decisions/0005-backend-layering-and-dependency-rules.md)는 Backend package-by-feature layer 책임, application public boundary, 허용 dependency, port/adapter, Worker delivery, transaction과 Spring composition의 canonical target입니다.
- [ADR 0006](../../decisions/0006-postgresql-flyway-migration-runtime.md)는 PostgreSQL/Flyway/runtime role 경계를, [ADR 0010](../../decisions/0010-backend-auth-authority-and-opaque-session.md)~[ADR 0012](../../decisions/0012-account-withdrawal-and-kakao-unlink-consistency.md)는 Backend-authoritative auth/session/OAuth/withdrawal 경계를 소유합니다.
- [ADR 0017](../../decisions/0017-static-web-direct-backend-routing.md)은 request-time Web BFF 없는 static routing과 Backend terminal authority를 정하고, [ADR 0018](../../decisions/0018-static-web-detail-v2-routing.md)은 browser namespace를 exact relative same-origin `/api/v1/** + /api/v2/**` descendant로 확장합니다. Endpoint별 direct transport와 cache-safe build 계약은 Reviewed `static-web-direct-backend-contract`이 소유하며 loopback source merge가 production edge/runtime 배포 완료를 뜻하지 않습니다.
- [ADR 0016](../../decisions/0016-harness-validation-depth-and-application-breadth.md)은 Backend test-only focused Work gate를, [ADR 0020](../../decisions/0020-harness-spec-scoped-validation.md)은 관련 Backend package baseline으로 닫는 Closure와 legacy full 경계를 소유합니다.
- [ADR 0026](../../decisions/0026-validation-test-fixture-pruning.md)은 ADR 0021의 ordinary wall-clock smoke와 automatic full-timing routing을 대체하고 deterministic receipt validator 및 explicit timing/benchmark 권위를 유지합니다.
- 새로 추가하거나 실질 변경하는 Backend code는 이 ADR들을 따르거나 Approved feature spec에 exact deviation, 영향 layer/port와 제거 계획을 기록합니다.
- Extraction과 auth의 executable architecture tests는 각 package가 실제 검사하는 범위만 준수 claim으로 사용합니다. 한 feature의 검사 결과를 Backend 전체 claim으로 확대하지 않습니다.

## Rules

- Backend production code는 `com.pinpop.<feature>` 아래 책임이 있는 `api`, `worker`, `application`, optional `domain`, `infrastructure`, `bootstrap`만 만들고 generic `common`/`shared` dumping ground를 추가하지 않습니다.
- API와 Worker inbound는 자기 wire mapping만 소유하고 `application.port.in`을 통해 use case를 호출합니다. 다른 feature가 호출할 수 있는 유일한 synchronous public boundary도 `application.port.in`입니다.
- Application/domain은 framework-independent하게 유지하고 concrete provider, inbound transport와 composition detail을 import하지 않습니다. Infrastructure adapter는 self-register하지 않으며 bootstrap이 port별 production binding과 transaction/delivery mechanism을 구성합니다.
- Request body의 사용자 식별자를 소유권 근거로 신뢰하지 않습니다. Authenticated principal, same-subject lock, opaque credential digest와 DB state가 authority입니다.
- Relative same-origin Web client가 소비하는 exact `/api/v1/**`와 `/api/v2/**` descendant request는 application BFF의 schema·credential 변환 없이 Backend public API에서 끝납니다. Backend가 OAuth callback과 provider wire, session/host-only cookie/CSRF/principal, Origin/Fetch Metadata, authorization, request/body/query cap, strict parsing, idempotency, response status/body와 private-data observation의 terminal authority를 유지합니다.
- 세 유료 동기 POST(`/api/v1/extraction-previews`, `/api/v1/place-candidate-resolutions`, `/api/v2/place-candidate-resolutions`)는 body decode와 provider 호출 전에 인증합니다. Web은 browser-managed host-only cookie와 existing CSRF만, Native는 Bearer access token만 사용합니다. Trusted edge와 static origin은 principal, credential 또는 API business 결과를 재구성하지 않습니다.
- Static `/auth/kakao/native`와 `/archive/{cardId}` one-shell source/static-serving policy는 Web surface가, production cache/privacy header parity와 `/api/v1/** + /api/v2/**` path/origin routing은 후속 edge deployment contract가 소유합니다. Trusted edge는 principal, credential, detail identity 또는 API business result를 재구성하지 않습니다. Backend source merge나 loopback evidence를 production runtime, Cloudflare/S3 delivery 또는 external rollout evidence로 확대하지 않습니다.
- Token, password, credential, Kakao subject/profile, subject HMAC, private payload와 raw URL/query를 log, metric tag, retained report 또는 일반 error body에 남기지 않습니다.
- Auth observation은 R50 closed `channel/stage/outcome/reason/provider=kakao`와 numeric latency만 사용합니다. Cleanup/backlog/readiness는 identifier-free aggregate만 제공합니다.
- API error, validation, idempotency, 상태 전이, retry와 retention은 활성 Approved spec에서 먼저 계약합니다.
- Infra/deploy/credential/provider enable은 source merge와 분리된 high-risk execution approval를 요구합니다.

## Current Auth Inventory

- Explicit capability-gated Hikari DataSource 1, `JdbcClient` 1, primary transaction manager 1과 `postgresqlAuth` readiness가 API/Worker role에 구성됩니다. Capability-off에서는 DB bean/connection attempt가 0건입니다.
- Flyway V2는 `pinpop` schema의 exact 13 auth tables와 security-order sequence를 정의하고 application runtime은 DDL/Flyway를 실행하지 않습니다.
- Stateless Web host-cookie/CSRF와 Native Bearer session, refresh replay/reuse, policy re-consent, Kakao OAuth S256+Sync proof/fallback, signup continuation, withdrawal/tombstone/fence가 구현돼 있습니다.
- Auth unlink는 durable direct exchange, primary·1/5/30-minute retry·DLQ quorum queues, strict versioned envelope, mandatory confirmed publisher, manual commit-before-ACK listener와 DB event-ID receipt를 사용합니다.
- Worker operations는 expired active/unconfirmed session terminalization, 30-second reversible cleanup, 24-hour temporary metadata, exact 30-day receipt deadline, withdrawal retry와 DB-derived PII rekey를 bounded/replica-safe하게 실행합니다.
- `authOperations` readiness는 scheduled trigger 등록, 전용 executor running, initial complete sweep, lane heartbeat/stall, overdue aggregate, stale PII reference zero와 exact active unlink listener를 결합합니다. Unlink AMQP timestamp는 canonical `receivedAt`을 보존해 broker-native primary/retry-total/DLQ depth+oldest-age projection을 payload 열람 없이 가능하게 합니다.
- `PINPOP_AUTH_ENABLED`, serving/login/Sync/Native/unlink-ingress/operations/observability flags는 default-off입니다. Repository에는 production secret이나 enabled provider binding이 없습니다.

## Other Current Inventory

- Existing: extraction/model-inference/place-resolution provider adapters와 API/Worker role isolation
- Source-available default-off: 유료 동기 POST의 사용자 시간당 10건·동시 1건 admission, 비동기 시간당 20건·하루 100건 접수, API/Worker 공유 V12 provider budget과 typed admission 실패
- Default-off: extraction, model-inference, place-resolution, Kakao auth/provider와 owner-private saved-place detail v2 capabilities
- Absent: enabled production URL Preview orchestration, object storage/cache, production deployment/apply workflow와 live provider rollout

## Verification

Filename/package가 일치하는 package-private single top-level `*Test.java|*Tests.java`와 exact paired test가 함께 바뀐 package-private helper는 `harness:check`에서 exact class selector와 bounded same-package direct test consumer로 검사할 수 있습니다. Backend main/build/resource, 삭제·rename, public/unmatched/malformed seed 또는 ambiguous snapshot은 `be:check` aggregate로 승격합니다. Focused Pass는 non-test, cross-package 또는 indirect/transitive affected-test completeness가 아닙니다. `spec-impact-v1` Closure는 Backend source/test를 가진 live Work에 `be:check` package aggregate를 실행하고 별도 feature 통합 AC를 확인합니다. No-marker Approved의 기존 actual `harness:full` 및 explicit 계획은 유지합니다.

```bash
pnpm run be:test
pnpm run be:check
pnpm run auth:verify
```

`auth:verify`는 Backend auth unit/integration, disposable PostgreSQL/RabbitMQ, test-only JDK `HttpClient` non-loopback deny sentinel, loopback provider stub, Shared/Web/Native hostile suite와 private-data scan을 조합합니다. Live Kakao, shared/production DB migration, production Rabbit provisioning, secret binding 또는 deployment를 Pass로 주장하지 않습니다.

일반 `be:test/be:check`는 기존 회귀와 deterministic receipt validator/mutation rejection을 실행하지만 actual wall-clock composition smoke나 720회 성능 측정을 내장하지 않습니다. Work·Closure, direct `harness:full`과 repository fallback도 full timing을 자동 추가하지 않습니다. 전체 측정은 기존 `./backend/gradlew -p backend placeResolutionProviderScopedConcurrencyTimingReceipt --console=plain`과 CLI/schema/resources/study engine으로 유지하며 Approved 계획이 literal timing/benchmark command를 별도로 요구할 때만 실행합니다. Synthetic validator 성공은 실제 timing 또는 성능 evidence가 아닙니다.

## PP-210 quality/manual 구현 경계

품질 v4·manual search·composition과 legacy reader를 함께 유지한다. Controller는 auth/CSRF 뒤 bounded decode, 이후 paid admission 순서를 지킨다. Manual search 4096-byte body/512-byte query/32 KiB proof/64 KiB response 제한과 typed overflow를 함께 검사한다. Gemini v3 mapper와 snapshot validator는 같은 source ownership 정책을 사용한다. Diagnostic 모델 원문은 일반 logger가 아니라 private sink로만 전달하며 schema 경로별 projection과 마스킹을 거친다. QUALITY_V2 Job/result, proof4, V13-compatible reader는 producer off와 별개로 유지하고 async save 권한 잠금은 실제 저장 transaction에서 수행한다.

## Approved Naver neutral successor

[ADR 0035](../../decisions/0035-provider-neutral-place-identity.md)와 Naver spec D3는 browser의 exact relative same-origin `/api/v3/**` descendant를 기존 `/api/v1/**`, `/api/v2/**`에 추가한다. 공개 producer suffix는 map-place-searches, place-searches, place-address-searches, place-selection-proofs, place-candidate-resolutions, saved-place-cards/batch, saved-place-cards/from-map, saved-place-cards/source-information-comparisons와 extraction-jobs·알림 successor다. Web local development rewrite와 loopback도 이 namespace를 동일 Backend로 전달한다. 실제 rewrite/edge 변경은 후속 W2/W3/W4가 소유하며 W1 문서가 deployment 권위가 아니다.

Browser는 기존 host-only cookie/CSRF, Native는 Bearer를 사용한다. 인증·body/query cap·strict decode·rights/epoch·terminal 응답은 Backend가 소유하며 static export/request-time BFF 금지와 private no-store를 유지한다. Shared effectivePlaceProfile은 env를 읽지 않는 순수 정책이며 명시 NAVER_V1만 v3를 선택한다. 구 v1/v2 DTO/proof는 새 Naver 값을 받지 않는다. 외부 API의 401/403은 PinPop refresh/logout 사유가 아니다.

## Naver 공용 장소 식별 successor

Backend는 D9 public UUIDv5와 내부 ownerBindingId를 분리한다. V30 relation/marker·history/ACL/readiness를 함께 검증하며 새 권한·pool·provider activation을 추가하지 않는다. Local-only 공용 권리와 SERP 개인 링크 권리를 대체하지 않는다.


## Naver source 복구의 좁은 계약

Approved `naver-source-failure-recovery`의 R1–R12는 source-v3 optional tag/동일 owner literal evidence·policyVersion 분리, Naver source 전용 최대2회 모델 전송·예약·UNKNOWN, bounded named 재검색과 주소 tier 뒤 후보 보존을 허용한다. 다른 profile의 모델1회, manual/map/address-only·저장/proof/권리·공개 candidate/counter cap은 유지한다. 새 migration이나 runtime 한도/DB pool 변경은 없다.

R10–R11의 default-off 일반 내용 로그 event만 sanitized Caption/모델 JSON의 예외다. strict bounded redaction·7일 운영 수집 보존 확인이 필요하며 키/토큰/env/header/system prompt/raw exception이나 다른 private payload는 허용하지 않는다. 실제 collector 활성화는 별도 운영 작업이다. Job 읽기의 일시적 연결/SQL timeout은 닫힌 stage/category 진단과503/no-store로 매핑하며 job 쓰기/provider 호출·영구 오류 의미를 바꾸지 않는다.
