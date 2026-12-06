# ADR 0035: Owner-private provider-neutral place identity

## Status

Accepted

## Date

2026-10-14

## Context

Approved Naver 전환 spec의 D1~D8는 Naver 검색에 영구 장소 ID가 없으며 후보와 저장 이용 근거를 별도로 검증해야 한다는 전제로 UUID와 권리 revision을 고정한다. 이 결정은 ADR 0014의 Kakao provider row를 Naver identity로 재해석하지 않는 전향 successor다. 과거 accepted ADR과 Kakao 데이터는 변경하지 않는다.

## Decision

- 최초 저장의 단일 owner-locked JDBC transaction에서 UUIDv4 placeId를 발급한다. cardId와 구분한다. owner/epoch·관측·alias/key·카드/source·reward·receipt의 composite FK와 UNIQUE를 유지한다. alias, 완전한 이름/주소 tuple과 사용자 선택 순서로 판정하며 자동 merge나 Kakao bridge/backfill은 없다.
- immutable observation은 좌표 nullable pair/출처, provider category 원문과 저장 시 PinPop 5분류·policy v2를 보존한다. identity key와 reward key는 분리하고 원 tuple 동등성을 hash와 함께 검사한다. 층/호·30m·좌표 provenance 충돌은 exact-key 자동 연결을 막는다. reward group은 soft removal/복원·주소 변경에도 보존한다.
- MAP 선택 context revision은 non-null 0, SOURCE revision은 양수다. 후보별 digest는 관측·owner/epoch/context·identityChoice·options snapshot·권리 revision·비교 상태를 결속하며 배치 구성/순서와 독립이다. ordered root digest와 AEAD 목적은 별도다. 선택 proof 조합은 provider/UUID 생성 0회이며 W2에서 기존 AES-GCM envelope와 단일 transaction에 연결한다.
- D1 profile은 원출처별 account/app/evidence digest·닫힌 capability·정렬된 field allowlist·validity/retention/deletion을 결속한다. modelInput/rawPersistence는 false다. provider 파생 projection/key/result/receipt는 metadata-only rights bundle FK로 연결한다. rights purge는 observation·key·alias·선택/result/receipt를 지우고 카드의 projection 포인터를 함께 비우며 개인 source 설명과 이미 지급된 경제는 분리해 보존한다. owner/epoch purge tombstone은 재검증 전 신규 보상을 막는다. 유효한 현재 profile이 없는 read/replay도 fail-closed다.
- place_runtime_state와 cutover/purge metadata는 operator-owned이며 runtime은 SELECT만 한다. 새 immutable identity 관련 row는 SELECT/INSERT, identity status/current pointer/reward group/updated_at과 card projection pointer는 exact UPDATE만 한다. 기존 auth single pool/JdbcClient/transaction manager/role과 DML을 유지한다. 새 role, DB pool, 런타임 DDL/reset/DELETE 권한은 없다.
- V26/V27은 additive forward-only source이며 producer_enabled=false와 새 provider cap=0을 유지한다. 신뢰하는 migration history와 고정 PostgreSQL 18.4 catalog/ACL은 같은 Work에서 준비한다. MyHome v16 catalog는 보존하고 V26 성공 history 이후 v26만 검사한다. 실제 환경 적용·개발 reset·provider 활성화는 Reviewed closure 이후 별도 Terminal 승인이 필요하다.
- ADR 0005의 좁은 bootstrap deviation은 세 클래스(PaidAdmissionSchemaRequirement, ExtractionJobSchemaRequirement, PlaceIdentitySchemaRequirement)의 AuthSchemaRequirement/nested context·snapshot 의존성뿐이다. context는 한 health 호출의 기존 connection과 최초 5초 deadline에서 finite catalog metadata만 반환한다. business layer의 cross-feature concrete import, supplier JDBC, 새 checkout/시간 창, context 보관·thread 전달은 금지한다. 정적 routine evaluator는 보존한다. readiness 표준화 successor에서 세 caller/import/test를 함께 이전하여 이 예외를 제거한다. 확장은 새 Approved spec/ADR이 필요하다.

## Consequences

W1은 schema/ACL·순수 계약·준비 상태를 준비한다. W2는 Naver/주소 후보·서명·원자적 저장·neutral reader를 연결하고 W3는 앱 profile·선택/지도/필터를 연결한다. W4는 finite FK/JSON/string reset inventory와 권리 종료 도구를 준비한다. schema 준비나 합성 테스트는 실제 Naver 이용 근거 또는 운영 전환 완료를 뜻하지 않는다.
