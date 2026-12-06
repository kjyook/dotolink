# Domain: Auth & Identity

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Auth & Identity는 사용자가 누구인지, 어떤 session과 principal로 요청했는지, 특정 private resource의 소유권 판단에 사용할 identity를 제공한다.

## Owns

- user identity와 account status
- signup/login/logout/session lifecycle
- access/refresh token policy
- OAuth identity 연결
- principal과 role/authority
- authentication/authorization failure contract

## Does Not Own

- raw source와 card ownership business rule 자체
- extraction, canonical entity와 ranking
- share link token
- 공개 field allowlist

## Core Rules

1. private resource의 `userId`는 request body가 아니라 authenticated principal에서 결정한다.
2. access token에는 private source, memo, location 또는 provider credential을 넣지 않는다.
3. refresh token은 raw 형태로 persistence/log에 보관하지 않는다.
4. share token과 login session token은 별도 권한 체계다.
5. authentication 실패와 resource authorization 실패를 구분한다.
6. 계정 삭제·정지는 모든 private resource access에 일관되게 적용한다.

## Ownership Context

다른 도메인은 다음과 같은 최소 context만 받는다.

```ts
type RequestPrincipal = {
  userId: string;
  roles: string[];
  sessionId: string | null;
};
```

Password, token과 OAuth credential을 domain service에 전달하지 않는다.

## Anonymous And Share Context

초기 extraction Preview가 비로그인 세션을 허용한다면 feature spec에서 rate limit, session ownership과 data lifetime을 정의한다.

Share link visitor는 authenticated principal이 아니라 별도 `ShareAccessContext`로 판단한다. Share token을 user session으로 승격하지 않는다.

## Security And Telemetry

금지 로그:

- password/password hash
- raw access/refresh/share token
- OAuth provider credential
- email과 user ID를 metric tag로 사용
- private source와 location

실패 code와 action/outcome만 낮은 cardinality로 기록한다.

## Handoffs

- Input Sources와 Information Card에 principal user ID를 제공한다.
- Execution & Visit과 Map에 user-private projection context를 제공한다.
- Sharing & Social에 authenticated actor 또는 anonymous share context를 제공한다.

## Spec Checklist

- request body의 user ID를 소유권 근거로 신뢰하지 않는가?
- auth token과 share token을 분리하는가?
- 비로그인 preview의 lifetime/rate-limit가 있는가?
- token/credential이 log, metric, DTO에 노출되지 않는가?
- 401과 403 의미가 일관적인가?
