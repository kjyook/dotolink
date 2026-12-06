# Domain: Sharing & Social

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Sharing & Social은 개인 정보 카드를 다른 사용자 또는 링크 방문자에게 안전하게 공유하고, 친구 관계·댓글·반응·공동 선택을 관리하는 도메인이다.

## Owns

- card visibility
- 특정 수신자와의 share relation
- share invitation lifecycle
- view/comment/edit permission
- link token, expiry와 revocation
- friend request와 friendship lifecycle
- comment, reaction, vote와 moderation boundary
- 외부 공개 field allowlist
- share access audit

## Does Not Own

- 정보 카드 생성과 canonical data 수정
- extraction source와 private evidence
- 방문 plan/ranking
- 전체 사용자 인증 정책
- 지도 viewport

## State Axes

### Visibility

```text
PRIVATE
FRIENDS
LINK_ONLY
PUBLIC
```

### Share Relation Status

```text
PENDING
ACCEPTED
DECLINED
REVOKED
EXPIRED
```

### Permission

```text
VIEW
COMMENT
EDIT
```

### Friendship Status

```text
PENDING
ACCEPTED
DECLINED
BLOCKED
REMOVED
```

이 네 상태는 서로 다른 소유자와 lifecycle을 가진다. `card.shareState` 하나로 합치지 않는다.

## Business Rules

1. 모든 user card는 기본 private이다.
2. 친구 관계가 있다고 모든 card가 자동 공유되지 않는다.
3. share link는 raw source 전체 접근권이 아니다.
4. 사용자마다 share relation과 permission이 다를 수 있다.
5. revoke/expire는 모든 조회 경로와 cache에서 일관되게 적용한다.
6. edit permission이 canonical place 수정 권한을 의미하지 않는다.
7. block 상태는 기존 share relation과 notification 동작에 우선한다.

## Public Field Allowlist

Feature spec이 더 좁게 제한할 수 있는 기본 후보:

- card title
- canonical place/event public name
- category
- region label
- period/deadline label
- price label
- representative thumbnail
- owner가 작성한 공유 설명

기본 금지:

- raw private source
- 개인 memo/tags
- OCR/caption 원문
- 사용자 위치와 방문 이력
- provider credential와 internal confidence trace

## Token Rules

- share token은 로그인 token과 별도다.
- 저장 시 raw token이 아니라 hash를 사용한다.
- 만료와 철회 시각을 기록한다.
- access log에 raw token을 남기지 않는다.
- 비회원 입력에는 rate limit과 moderation이 필요하다.

## Query Projection

`SHARED_WITH_ME`는 card 저장 상태가 아니라 현재 사용자와 card의 관계다.

응답은 다음 capability를 제공할 수 있다.

```ts
type ShareCapabilities = {
  canView: boolean;
  canComment: boolean;
  canEditSharedCopy: boolean;
  canReshare: boolean;
};
```

## Failure And Fallback

- expired/revoked token: 접근 거부와 안전한 안내
- owner card deleted/archived: policy에 따라 tombstone 또는 접근 거부
- comment rate limited: retry-after 제공
- blocked friendship: share/comment notification 중단
- partial card share: missing/private field를 제외한 allowlist projection만 제공

## Handoffs

### From Information Card

- owner share intent
- owner가 공유 후보로 선택한 card field와 canonical public reference
- card ownership/private-field classification context

Sharing & Social이 visibility, recipient permission, public allowlist, token access와 share capability를 계산한다. Information Card가 전달한 field를 그대로 외부에 노출하지 않고 현재 actor/share context에 맞는 authorized projection을 반환한다.

### From Other Domains

- Execution & Visit에서 owner의 share action intent와 plan/card reference를 받는다. Execution이 authorized projection이나 외부 노출 field를 미리 결정하지 않는다.
- Place & Event Data에서 public display facts만 받는다.
- Map & Location에서 location privacy가 적용된 label만 받는다.
- Auth & Identity에서 principal을 받되 link visitor는 별도 share context로 처리한다.

## Observability

- share create/open/accept/revoke/expire
- visitor conversion
- comment/reaction/vote count
- denied access reason
- moderation/rate-limit count

Token, raw URL, memo와 user location은 telemetry에 남기지 않는다.

## Spec Checklist

- visibility, relation, permission과 friendship을 분리하는가?
- 공유 전 기본값이 private인가?
- 외부 노출 field가 allowlist인가?
- revoke/expire가 모든 cache와 조회에 적용되는가?
- token을 hash로 보관하고 log에서 제거하는가?
- edit 권한이 canonical entity 수정으로 확장되지 않는가?
- Information Card의 owner intent/candidate field와 Sharing이 계산한 authorized projection/capability가 구분되는가?
