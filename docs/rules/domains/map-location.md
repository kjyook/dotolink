# Domain: Map & Location

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Map & Location은 사용자 위치 권한, nearby 검색, 지도 viewport, marker/list projection과 외부 지도 딥링크를 책임진다.

추출 단계의 map candidate lookup이나 canonical identity resolution과 지도 화면 조회를 구분한다.

## Owns

- 사용자 위치 permission state
- nearby radius와 viewport query
- 지도 marker/list 경량 projection
- clustering과 pagination/windowing
- spatial index/cache key 전략
- 외부 지도 앱 딥링크
- 지도 payload 성능

## Does Not Own

- OCR/AI extraction
- Naver/Kakao 후보를 canonical place로 확정
- 전체 execution ranking
- GPS 방문 완료 최종 판정
- 공유 권한
- raw user location analytics

## Three Different Map Uses

### Extraction Candidate Lookup

텍스트 단서로 장소 후보를 보강한다. AI Extraction이 소유하며 결과는 observation이다.

### Canonical Fact Verification

기존 place/event identity와 fact를 검증한다. Place & Event Data가 소유한다.

### Product Map Display

사용자 주변 card/place를 viewport에 표시한다. Map & Location이 소유한다.

세 목적의 provider contract, cache와 retention을 공유한다고 가정하지 않는다.

## Location Privacy

- 정확한 사용자 좌표는 private이다.
- 위치 권한은 필요한 시점에 이유와 함께 요청한다.
- 권한 거부 시 목록·지역 선택 fallback을 제공한다.
- 정확한 위도/경도를 analytics tag나 공개 cache key로 사용하지 않는다.
- public place cache와 user-private queue overlay를 분리한다.

## Viewport Projection

지도 목록에는 경량 field만 포함한다.

```text
place/card reference
display name
category
latitude/longitude if display-licensed
queue relation
distance label
thumbnail
minimal event status
```

상세 영업시간, source evidence, memo와 전체 description은 별도 조회한다.

## Cache Principles

- H3/geohash/grid cell과 zoom/category/time window를 조합한다.
- private user overlay는 public place cache와 분리한다.
- provider TTL과 domain freshness를 분리한다.
- location precision을 cache key에 과도하게 노출하지 않는다.

## Failure And Fallback

- permission denied: region/list fallback
- inaccurate location: 넓은 radius 또는 수동 지역
- provider map unavailable: PinPop list와 외부 link fallback
- too many markers: clustering/top-N
- missing coordinates: address-only card and map exclusion warning

## Handoffs

- Place & Event Data에서 display 가능한 좌표·category·public field를 받는다.
- Execution & Visit에서 user-private queue/priority projection을 받는다.
- Sharing & Social에는 위치 privacy가 적용된 label만 제공한다.

## Observability

- permission outcome
- viewport latency and payload size
- marker count/clustering
- cache hit rate
- nearby result rate
- external map deep-link click

사용자의 정확한 좌표를 metric tag로 사용하지 않는다.

## Spec Checklist

- extraction lookup, canonical verification과 product map을 구분하는가?
- user location과 public place cache를 분리하는가?
- 권한 거부 fallback이 있는가?
- viewport payload가 상세 card 전체를 포함하지 않는가?
- provider 좌표의 표시·저장 권리가 확인됐는가?
