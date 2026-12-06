# PinPop Domain Reference

Status: Proposed

Last updated: 2026-07-21

## Purpose

이 디렉터리는 PinPop의 비즈니스 도메인, 책임 경계, 공통 용어와 설계 불변식을 설명한다. 새 feature spec을 작성하거나 관련 코드를 변경할 때 문제를 어느 도메인이 소유하는지 판단하기 위한 참고 자료다.

모든 spec-gated planning은 이 README를 먼저 읽고, affected domain 문서의 Owns, Does Not Own, invariant와 handoff를 확인한다. Feature spec은 참조한 문서와 채택한 계약, handoff 영향, deviation을 자체 범위 안에 다시 명시한다.

현재 저장소에는 아래 도메인의 실제 구현, DB, queue, provider 연동이 존재하지 않는다. 따라서 이 문서들은 현재 구현 계약이나 승인된 API 계약이 아니다.

구체적인 API, 데이터 schema, 상태 전이, provider, 보존 기간과 threshold는 승인된 feature spec 또는 ADR에서 확정한다.

## Authority

문서가 충돌하면 다음 우선순위를 따른다.

1. 승인된 `docs/specs/features/<feature-slug>/spec.md`
2. accepted `docs/decisions/*.md`
3. `docs/rules/product-principles.md`와 `docs/rules/surfaces/`
4. 구현된 현재 상태를 기록한 `docs/architecture/current-state.md`
5. 이 디렉터리의 Proposed Domain Reference
6. `docs/architecture/proposals/`와 일회성 설계 메모·대화

Domain Reference는 필수 planning input이지 구현 승인이 아니다. Spec을 대신하거나 승인되지 않은 구현을 정당화하지 않으며, current-state와 충돌하면 현재 구현을 임의로 재해석하지 않고 feature spec 또는 ADR에서 차이를 해소한다.

## Domain Map

```mermaid
flowchart LR
    AUTH["Auth & Identity"] --> INPUT["Input Sources"]
    AUTH --> CARD["Information Card"]
    AUTH --> EXEC["Execution & Visit"]
    AUTH --> MAP["Map & Location"]
    AUTH --> SHARE["Sharing & Social"]
    INPUT --> ACQ["Source Acquisition"]
    INPUT --> CARD
    ACQ --> EXT["AI Extraction"]
    EXT --> PED["Place & Event Data"]
    EXT --> CARD
    PED --> CARD
    PED --> EXEC
    PED --> MAP
    PED --> SHARE
    CARD --> EXEC
    CARD --> SHARE
    EXEC --> MAP
    EXEC --> SHARE
    MAP --> SHARE
    OPS["Ops & Observability"] -->|quality feedback| EXT
    OPS -->|review decision| PED
    AUTH -. telemetry .-> OPS
    INPUT -. telemetry .-> OPS
    ACQ -. telemetry .-> OPS
    EXT -. telemetry .-> OPS
    PED -. telemetry .-> OPS
    CARD -. telemetry .-> OPS
    EXEC -. telemetry .-> OPS
    SHARE -. telemetry .-> OPS
    MAP -. telemetry .-> OPS
```

실선은 domain data/control handoff, domain에서 Ops로 향하는 점선은 business decision을 소유하지 않는 telemetry handoff를 의미한다. Ops의 quality/review feedback은 관측 결과를 반환하지만 원본 domain 결정을 대신하지 않는다.

## Documents

| Domain | Owns |
| --- | --- |
| [Input Sources](input-sources.md) | 사용자 입력, 원본 식별, 소유권, 입력 중복 판단 |
| [Source Acquisition](source-acquisition.md) | URL 검증, 접근 권리, 안전한 fetch, redirect, coverage |
| [AI Extraction](ai-extraction.md) | evidence에서 구조화된 장소·이벤트 초안 후보 생성 |
| [Place & Event Data](place-event-data.md) | canonical 장소·이벤트와 공용 fact 검증 |
| [Information Card](information-card.md) | 수정 가능한 초안, 사용자 개인 카드, 표시 projection |
| [Execution & Visit](execution-visit.md) | 방문 계획, 실행 상태, 방문 기록과 행동 |
| [Sharing & Social](sharing-social.md) | 공개 범위, 공유 관계, 권한, 친구·댓글·반응 |
| [Map & Location](map-location.md) | 사용자 위치, 지도 조회, nearby와 viewport 표현 |
| [Auth & Identity](auth-identity.md) | 사용자 식별, 세션, principal과 소유권 근거 |
| [Ops & Observability](ops-observability.md) | 실패 관측, 비용, latency, 품질 평가와 review queue |

## Cross-domain Invariants

### CBT is a provenance-preserving fast path

CBT는 `Caption`, `Body`, `Visible Text`의 앞글자를 따서 부르는 deterministic text evidence bundle이다.

- 세 channel을 하나의 문자열로 섞지 않고 channel, locator, collection time과 coverage를 보존한다.
- 수집하지 못한 channel을 빈 문자열이나 정보 없음으로 바꾸지 않고 omitted reason을 남긴다.
- CBT가 critical field에 충분한 evidence를 제공하면 OCR/AI/browser enrichment를 생략할 수 있다.
- CBT는 confidence threshold, canonical promotion gate 또는 source access 권한이 아니다.

### Source, draft, canonical data are different

```text
Raw Source
  -> Evidence
  -> Extraction Draft
  -> User Confirmation or Canonical Resolution
  -> User Card / Canonical Place & Event
```

- 원본은 사용자가 제공했거나 허용된 방식으로 수집한 자료다.
- evidence는 원본에서 관찰된 문장, metadata, OCR 영역 또는 provider 관측이다.
- extraction draft는 수정 가능한 후보이며 공용 사실이 아니다.
- canonical place/event는 별도 검증을 통과한 공용 entity다.
- 사용자 메모와 사용자 수정값은 기본적으로 private이며 공용 fact에 자동 승격하지 않는다.

### State belongs to an owner

하나의 `state`에 모든 의미를 넣지 않는다. 상태를 정의할 때 누구의 상태인지 먼저 쓴다.

- acquisition status: 원본을 얼마나 수집했는가
- extraction status: 후보 생성이 어디까지 진행됐는가
- place/event status: 장소가 운영 중인지, 이벤트가 종료됐는가
- user card status: 사용자가 저장·보관·삭제했는가
- visit plan status: 방문을 계획·완료·취소했는가
- share status: 특정 수신자가 공유를 수락·거절·만료했는가

목록 화면은 새로운 상태를 만들기보다 여러 상태의 query projection으로 구성한다.

### Evidence before promotion

- non-null 추출 필드는 하나 이상의 evidence reference를 가져야 한다.
- confidence는 진실의 확률이 아니라 특정 정책 버전이 계산한 추출 신뢰도다.
- 높은 confidence만으로 source coverage 부족, access 차단 또는 provider 충돌을 무시하지 않는다.
- `NO_CANDIDATE_FOUND`, `SOURCE_INCOMPLETE`, `POLICY_BLOCKED`를 구분한다.

### Access and processing rights are gates

- 기술적으로 접근 가능하다는 사실이 수집·저장·외부 전송 권리를 의미하지 않는다.
- private, 삭제, 지역 제한, 로그인 제한 콘텐츠는 자동 우회하지 않는다.
- Playwright는 entitlement, login wall, CAPTCHA 또는 private post 우회 수단이 아니다.
- CAPTCHA나 추가 인증은 자동 해결하지 않고 사용자 개입 또는 unsupported 상태로 전환한다.
- 외부 provider payload는 저장·캐시·표시·결합 권한이 확인되기 전까지 transient observation으로 취급한다.

### Safe fallback

Fallback은 실패를 숨기기 위한 무한 재시도가 아니다.

```text
cheap and authorized evidence
  -> bounded enrichment
  -> typed partial result
  -> user input or operator review
```

- 일시적 실패만 bounded retry한다.
- 접근 제한, 정책 차단, 정보 부족은 모델/provider를 바꿔 우회하지 않는다.
- budget, timeout 또는 coverage 부족으로 필수 검증이 생략되면 자동 확정하지 않는다.

### Feature-level UX contracts stay in feature specs

Domain Reference의 failure code, fallback과 projection은 도메인 수준의 의미만 제공한다. Loading, Empty, Error, retry interaction, focus management, screen-reader announcement, keyboard/touch target을 포함한 접근성 상세 계약은 각 후속 feature spec이 UI 상태·동작·AC로 확정한다.

### Public and private data stay separate

- canonical place/event와 공개 가능한 fact는 public 후보 영역이다.
- raw source, 개인 메모, 개인 방문 상태, private OCR 원문과 사용자 위치는 private이다.
- public fact 변경은 user override를 덮어쓰지 않는다.
- 공유 API는 명시적인 field allowlist를 사용한다.

## How To Use These Documents In A Spec

1. 이 README와 변경이 닿는 domain document를 읽는다.
2. Affected domains와 exact domain reference path를 feature spec에 적는다. 관련 domain이 없어도 README 검토를 생략하지 않고 `none`의 구체적 이유를 적는다.
3. 책임 경계, non-goal, 이번 feature가 채택하는 API/data/state/security/UI 계약을 spec에 구체적으로 적는다.
4. Domain handoff 영향을 `source -> target`으로 적고 영향이 없으면 구체적 이유를 적는다.
5. Domain Reference와 다른 결정을 한다면 결정, 이유, 영향 domain과 권위 reference를 spec에 적는다.
6. 여러 feature에서 반복될 장기 구조 결정이면 ADR 후보로 올린다.
7. 구현 완료 후 실제 현재 상태는 `docs/architecture/current-state.md`에 반영한다.

Domain reviewer 배정이나 별도 Pass는 요구하지 않는다. Planner와 Main의 영향 분석을 사용자가 spec과 함께 승인하며 work/closure의 독립 Verifier·Reviewer는 유지한다.

## Change Checklist

- 이 변경이 새 API/data/state 계약을 만드는가?
- source, draft, canonical, user-private 데이터가 섞이지 않는가?
- CBT channel별 coverage와 provenance가 유지되고 누락이 empty value로 바뀌지 않는가?
- 상태의 소유자가 명확한가?
- fallback이 접근 권리나 필수 검증을 우회하지 않는가?
- 실패와 부분 성공을 프론트가 문자열 분석 없이 구분할 수 있는가?
- 외부 호출의 timeout, budget, retention과 telemetry가 spec에 있는가?
- 관련 domain handoff가 acceptance criteria로 검증되는가?
- Loading/Empty/Error/retry/접근성 상세 계약이 feature spec으로 내려갔는가?
