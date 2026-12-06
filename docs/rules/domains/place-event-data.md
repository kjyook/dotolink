# Domain: Place & Event Data

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Place & Event Data는 여러 source와 extraction candidate가 같은 장소·이벤트를 의미하는지 판단하고, 검증 가능한 공용 entity와 fact를 관리하는 도메인이다.

이 도메인은 raw extraction을 생성하지 않는다. Candidate를 canonical entity로 승격하거나 보류하고, 동일 상호 다지점과 같은 identity 문제를 책임진다.

## Owns

- canonical place identity
- canonical event identity
- place-event relationship
- entity fact와 provenance
- duplicate/merge candidate
- 동일 상호 다지점 분리
- event start/end/validity와 freshness
- external provider observation 평가
- public fact promotion, rejection와 review routing
- user report를 public candidate로 접수하는 경계

## Does Not Own

- raw source 수집
- Playwright/OCR/LLM 실행
- source 이해를 위한 1차 candidate lookup
- 사용자 memo와 개인 card state
- 방문 계획과 ranking
- 공유 링크 권한
- 지도 viewport 최적화

## Core Entities

미래 persistence 설계 후보이며 현재 구현 계약이 아니다.

```text
CanonicalPlace
CanonicalEvent
EntityFact
PlaceEventLink
MergeCandidate
ProviderObservation
UserOverride
```

## Place And Event Are Different

- Place는 비교적 지속되는 물리적 또는 운영 entity다.
- Event는 특정 기간과 주제를 가진 occurrence다.
- 같은 장소에서 여러 이벤트가 열릴 수 있다.
- 같은 이름의 팝업이 다른 기간·장소에서 열릴 수 있다.
- Event 종료가 Place 삭제를 의미하지 않는다.

## Entity Fact

Fact는 entity column 하나로 덮어쓰기보다 provenance와 유효 기간을 가진 observation으로 관리할 수 있다.

```ts
type EntityFact<T> = {
  entityId: string;
  factType: string;
  value: T;
  sourceType: string;
  sourceRef: string | null;
  collectedAt: string;
  confidence: number | null;
  verificationStatus:
    | "CANDIDATE"
    | "AUTO_VERIFIED"
    | "USER_CONFIRMED_PRIVATE"
    | "REVIEWED"
    | "REJECTED";
  validFrom: string | null;
  validUntil: string | null;
};
```

## Identity Resolution

장소 match는 하나의 신호로 결정하지 않는다.

- normalized name
- branch name
- road/lot address
- coordinates and distance
- phone
- official URL
- category
- building/floor
- source quality and collected time

이름만 같은 chain은 자동 merge하지 않는다. Provider 하나의 place ID 또는 네이버·카카오 일치만으로 공용 identity를 확정하지 않는다.

## Match State

```text
EXISTING_EXACT
EXISTING_POSSIBLE
NEW_TO_PINPOP
UNRESOLVED
CONFLICTED
```

`NEW_TO_PINPOP`은 세상에 새로 생긴 장소라는 뜻이 아니라 현재 PinPop canonical dataset에서 match를 찾지 못했다는 뜻이다.

## Public And Private Boundary

Public candidate:

- canonical place/event ID
- 검증된 display name/category/location
- license가 허용한 public fact

Private:

- user memo
- user card state
- user override
- raw private source와 OCR text
- user location and visit history

사용자 수정값은 public fact candidate가 될 수 있지만 즉시 다른 사용자에게 반영하지 않는다. Public fact update가 private override를 덮어쓰지 않는다.

## Provider Observation Boundary

지도와 web provider 응답은 세 층으로 구분한다.

```text
provider raw response
provider observation
PinPop canonical claim
```

- raw response는 provider 약관이 허용한 TTL과 저장 범위만 사용한다.
- provider observation은 누가 언제 무엇을 반환했는지 나타낸다.
- canonical claim은 독립 evidence와 promotion rule을 통과한 PinPop의 판단이다.
- identity가 잠기기 전 provider A의 이름과 provider B의 주소를 하나의 장소처럼 합치지 않는다.

Feature spec은 provider별 capability를 확인해야 한다.

```text
callAllowed
displayAllowed
rawPersistence
projectedFieldPersistence
providerIdPersistence
cacheTtl
derivedDecisionPersistence
crossProviderCombinationAllowed
modelInputAllowed
```

## Freshness

- Place record는 쉽게 삭제하지 않고 운영 상태를 별도 관리한다.
- Event는 시작·종료·취소 상태와 valid period를 가진다.
- 종료된 이벤트도 사용자 방문 기록에서는 유지한다.
- 영업시간, 가격, 주차와 예약 정책은 변동성이 높은 fact다.
- cache TTL과 business validity를 같은 필드로 관리하지 않는다.

## Review Conditions

- 이름은 같지만 주소가 다름
- 주소는 같지만 이름·category가 다름
- chain 지점 discriminator 부족
- place와 event identity가 뒤섞임
- 날짜·가격·영업시간이 출처마다 충돌
- popup/event 종료일이 불명확
- provider observation이 서로 충돌
- user report와 public fact가 충돌
- retention/license가 불명확

## Handoffs

### From AI Extraction

- place/event candidates
- evidence bundle
- coverage and conflict status
- provider observations
- field confidence and warnings

### To Information Card

- canonical ID or unresolved status
- public display projection
- exact/possible match state

### To Execution & Visit

- actionable location/date facts
- event validity and availability

### To Map & Location

- license-approved coordinates/category/display fields

### To Sharing & Social

- license-approved canonical public display facts only

## Observability

- exact/possible/new/unresolved rate
- merge candidate rate
- critical false merge count
- provider disagreement rate
- fact freshness and stale rate
- review backlog and decision latency
- user correction acceptance/rejection rate

## Spec Checklist

- Place와 Event identity를 분리하는가?
- 이름만으로 chain 지점을 merge하지 않는가?
- candidate, provider observation과 canonical claim을 구분하는가?
- provider 저장·표시·결합 권리를 확인했는가?
- public/private override 경계가 유지되는가?
- freshness와 cache TTL이 분리되는가?
- ambiguity와 conflict가 자동 merge가 아니라 review로 가는가?
