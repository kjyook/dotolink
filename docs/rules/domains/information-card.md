# Domain: Information Card

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Information Card는 비정형 source에서 얻은 장소·이벤트 정보를 사용자가 검토하고 실제로 저장·활용할 수 있는 형태로 표현하는 도메인이다.

추출 결과 화면, 사용자 개인 저장 카드와 공용 장소 entity를 구분한다. 정보 카드는 canonical place의 복사본이 아니며, 사용자 memo와 수정값을 보존하는 개인 context다.

## Owns

- extraction draft의 사용자 표시 projection
- 필드별 confidence/source/warning 표시
- 사용자 검토·수정 상태
- manual entry fallback
- 사용자 개인 memo와 tags
- 사용자 카드의 active/archive/delete lifecycle
- canonical place/event reference와 개인 override의 결합
- 초기 session-only draft 저장
- 카드 조회를 위한 owned/shared projection

## Does Not Own

- source fetch와 OCR/AI 추출
- canonical place/event merge
- 방문 계획과 방문 기록
- 친구 관계와 share token 권한
- 지도 viewport/nearby query
- 사용자 인증 principal 생성

## Three Different Objects

### Extraction Draft

아직 저장하지 않은 수정 가능한 결과다.

```text
lifetime: request or browser session
truth level: unverified candidate
owner: requesting user/session
```

### User Card

사용자가 저장하기로 선택한 개인 record다.

```text
lifetime: persistent after persistence spec
truth level: user-owned view
owner: authenticated user
```

### Canonical Place/Event

공용 검증을 통과한 장소·이벤트다. Place & Event Data가 소유한다.

User Card는 canonical ID가 없더라도 provisional draft로 존재할 수 있다. 추후 canonical match가 생겨도 사용자 memo와 private override를 덮어쓰지 않는다.

## Draft Field Model

```ts
type DraftField<T> = {
  value: T | null;
  confidence: number | null;
  sources: EvidenceReference[];
  warnings: WarningCode[];
  editState: "EXTRACTED" | "USER_EDITED" | "USER_ADDED";
};
```

- 사용자가 수정한 값은 원래 extracted value와 구분한다.
- 사용자 입력은 공용 fact verification을 의미하지 않는다.
- UI는 confidence 숫자만으로 저장 가능 여부를 판단하지 않는다.

## Card Contents

Feature spec에서 필요한 subset을 선택한다.

- source URL과 표시 가능한 원문 출처
- title과 representative image
- place/event type
- place/event name
- address/location hint
- start/end/deadline
- business hours
- parking status
- price range
- description/summary
- recommended visit time
- user memo
- warnings and missing fields

## Card State Axes

하나의 거대한 `cardState` enum을 만들지 않는다.

### Storage State

```text
ACTIVE
ARCHIVED
DELETED
```

### Ownership Relation

```text
OWNED
SHARED_WITH_ME
PUBLIC_VIEW
```

### Canonical Match

```text
EXISTING_EXACT
EXISTING_POSSIBLE
NEW_TO_PINPOP
UNRESOLVED
```

### Draft Completeness

```text
COMPLETE
PARTIAL
NEEDS_USER_INPUT
UNSUPPORTED
FAILED
```

방문, 공유 초대와 장소 운영 상태는 다른 도메인의 상태다.

## UI Projection

프론트는 의미 상태로부터 표시 모드를 결정한다. 초기 속도를 위해 backend가 projection hint를 제공할 수 있지만, 이 값은 authorization source of truth가 아니다.

```text
SHOW_EXISTING_PLACE
SHOW_NEW_PLACE_DRAFT
SHOW_POSSIBLE_MATCH
SHOW_PARTIAL_DRAFT
ASK_TO_SAVE_PARTIAL
ASK_FOR_ADDITIONAL_INFO
SHOW_UNSUPPORTED
SHOW_ERROR
```

실제 가능한 동작은 capability로 내려준다.

```ts
type CardCapabilities = {
  canEdit: boolean;
  canSave: boolean;
  canArchive: boolean;
  canDelete: boolean;
  canShare: boolean;
  canPlanVisit: boolean;
};
```

프론트가 owner/share/auth 상태를 다시 조합해 권한을 발명하지 않게 한다.

## User Actions

Fallback은 명시적인 사용자 action으로 표현한다.

```text
CONFIRM_DRAFT
SELECT_PLACE_CANDIDATE
SAVE_PARTIAL_CARD
PROVIDE_PLACE_NAME
PROVIDE_ADDRESS
UPLOAD_SCREENSHOT
RETRY
DISMISS
```

Action 상태는 카드 상태와 분리한다.

```text
PENDING
ACCEPTED
DECLINED
EXPIRED
CANCELLED
```

## Initial Session-only Draft

초기 검증에서는 persistent User Card를 만들지 않는다.

- `sessionStorage` 또는 명시된 test session만 사용한다.
- `localStorage`와 Backend persistence는 사용하지 않는다.
- 원문 HTML, cookie, token, private OCR payload를 저장하지 않는다.
- normalized draft와 user edits만 저장한다.
- refresh 후 같은 tab session에서 복구할 수 있다.
- 명시적 clear 시 즉시 제거한다.
- API의 늦은 응답이 사용자 수정값을 덮어쓰지 않도록 revision을 비교한다.

## Public And Private Boundary

기본 private:

- user memo
- user tags
- user edits and overrides
- saved/archived state
- visit and completion history
- raw source if private

공유 가능한 후보:

- canonical place public display field
- 사용자가 명시적으로 공유한 card title/image/description
- 별도 allowlist가 허용한 event/date/price label

사용자 수정값을 canonical place에 자동 반영하지 않는다.

## Query Projections

화면마다 새 상태를 만들지 않고 query로 표현한다.

```text
내가 저장한 카드: ownership=OWNED, storage=ACTIVE
친구가 공유한 카드: ownership=SHARED_WITH_ME
방문한 카드: visitCount > 0
곧 마감: event.endAt within N days
보관함: storage=ARCHIVED
```

## Failure And Fallback

| Extraction result | Card behavior |
| --- | --- |
| complete | 검토 가능한 prefilled draft |
| partial | missing/warning 표시 후 편집 가능 |
| no candidate | blank manual card with source URL |
| unsupported | 사용자 artifact/upload 또는 manual entry 제안 |
| retryable failure | retry와 manual entry 모두 제공 |
| possible existing match | 후보 선택을 요구하고 자동 merge하지 않음 |

## Handoffs

### From AI Extraction

- editable fields
- evidence/confidence/warnings
- candidate list
- completeness/result status
- recommended user action

### From Place & Event Data

- canonical reference
- public display facts
- possible/exact match status

### To Execution & Visit

- saved user card ID
- place/event reference
- actionable date/location facts

### To Sharing & Social

- owner share intent
- owner가 공유 후보로 선택한 card field와 canonical public reference
- private field classification에 필요한 card ownership context

Information Card는 visibility, recipient permission, public allowlist와 share capability를 결정하지 않는다. Sharing & Social이 authorized projection과 capability를 계산해 조회 context에 반환한다.

## Observability

- preview started/completed/partial/failure
- field edit rate
- manual fallback entry rate
- partial draft save intent
- retry rate
- session restore/clear result

원문 URL, memo와 user-entered private content를 analytics payload에 넣지 않는다.

## Spec Checklist

- Extraction Draft, User Card와 Canonical Entity를 구분하는가?
- 각 상태의 소유자가 명확한가?
- partial/failure에서도 manual input으로 진행 가능한가?
- 사용자 수정값이 extracted value와 분리되는가?
- session-only의 정확한 저장 위치와 종료 조건이 있는가?
- capabilities를 backend authorization과 일치시킬 계획이 있는가?
- private override가 public fact 변경으로 덮어써지지 않는가?
- Sharing으로 owner intent와 candidate field만 넘기고 visibility/capability를 카드가 발명하지 않는가?
- Loading/Empty/Error/retry/접근성 상세 계약이 후속 feature spec에 있는가?
