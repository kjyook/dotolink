# Domain: Execution & Visit

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Execution & Visit는 저장한 정보 카드를 실제 방문과 행동으로 이어주는 도메인이다. PinPop의 제품 흐름인 `저장 -> 구조화 -> 실행 후보 -> 방문/완료`에서 실행 후보 이후를 책임진다.

## Owns

- 방문 계획과 일정
- 이번 주·근처·나중에 보기 같은 실행 queue projection
- 방문 기록과 재방문 횟수
- 길찾기, 캘린더, 공유, 원본 보기 같은 action availability
- actionability score와 deterministic ranking
- 완료·취소·보관 전이와 audit event

## Does Not Own

- extraction draft와 source evidence
- canonical place/event identity
- user card 저장·삭제 lifecycle 자체
- 지도 viewport와 위치 cache
- 공유 링크 권한
- 인증 세션

## Separate Objects

### Visit Plan

앞으로 할 방문 의도다.

```text
PROPOSED
SCHEDULED
COMPLETED
CANCELLED
```

### Visit Record

실제 발생한 방문이다. 같은 card/place에 여러 record가 존재할 수 있다.

```ts
type VisitRecord = {
  visitedAt: string;
  completionMethod: "USER_CONFIRMED" | "LOCATION" | "EVIDENCE";
  rating: number | null;
  memo: string | null;
};
```

`VISITED` boolean만 두면 재방문과 이력을 잃으므로 record를 별도로 관리한다.

### Queue Projection

사용자에게 지금 보여줄 실행 후보의 projection이다. 저장 카드의 source of truth가 아니다.

```text
INBOX
THIS_WEEK
NEARBY
DONE
ARCHIVED
IGNORED
```

실제 상태 전이는 feature spec에서 단순화하거나 확장한다.

## Business Rules

1. 종료된 이벤트는 신규 실행 추천에서 제외하지만 과거 방문 기록은 보존한다.
2. 위치 권한이 없어도 목록 기반 계획·완료가 가능해야 한다.
3. MVP ranking은 deterministic rule을 우선한다.
4. AI는 ranking source of truth가 아니라 설명 문구 생성에 제한적으로 사용할 수 있다.
5. 같은 action event의 중복 기록을 방지한다.
6. queue status, visit plan과 visit history를 하나의 card state로 합치지 않는다.

## Action Availability

- 주소 또는 좌표가 있으면 `NAVIGATE`
- event 날짜가 있으면 `ADD_CALENDAR`
- deadline이 있으면 `SET_REMINDER`
- Sharing & Social이 현재 actor/share context에 대해 반환한 capability가 허용하면 `SHARE`
- 방문 가능한 장소면 `MARK_VISITED`
- 표시 가능한 원문 URL이 있으면 `OPEN_SOURCE`

UI는 capability를 사용하고 조건을 독자적으로 발명하지 않는다.

## Ranking

가능한 feature:

- deadline urgency
- distance fit
- category preference
- information completeness
- event availability
- user explicit priority
- cost burden

가중치와 threshold 변경은 제품 행동을 바꾸므로 feature spec과 회귀 지표가 필요하다.

## Failure And Fallback

- 위치 권한 거부: 목록/주소 기반 fallback
- 낮은 GPS 정확도: 자동 완료 금지, 사용자 확인
- 종료일 불명확: reminder 제한 또는 확인 요청
- canonical match 없음: provisional card로 수동 계획 가능 여부를 spec에서 결정
- event 종료: 새 계획 차단, 기록 조회 허용

## Handoffs

- Information Card에서 saved card와 actionable facts를 받는다.
- Place & Event Data에서 location/date/availability를 받는다.
- Map & Location에 nearby 대상과 user-private queue projection을 제공한다.
- Sharing & Social에 owner의 share action intent와 plan/card reference를 제공한다. Authorized projection과 외부 노출 field는 Sharing & Social이 결정한다.

## Observability

- plan created/completed/cancelled
- queue movement
- action click
- visit completion and method
- time from save to first action
- expired event plan count

개인 위치와 방문 상세는 analytics allowlist 밖으로 노출하지 않는다.

## Spec Checklist

- 저장 상태, 계획 상태, 방문 기록을 분리했는가?
- 여러 번 방문할 수 있는가?
- 종료된 이벤트 처리와 과거 기록 보존이 일치하는가?
- 위치 권한이 없을 때 fallback이 있는가?
- ranking이 결정론적이고 비교 가능한가?
- 가능한 action이 capability 계약으로 내려가는가?
