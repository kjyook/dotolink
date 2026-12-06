# Domain: Source Acquisition

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Source Acquisition은 source reference로부터 처리에 필요한 문서와 media manifest를 허용된 방식으로 수집하고, 무엇을 얼마나 관찰했는지 기록하는 도메인이다.

이 도메인은 장소를 추출하거나 AI 결과를 판단하지 않는다. 안전하고 설명 가능한 evidence input을 만드는 것이 책임이다.

## Owns

- URL validation과 normalization의 network 경계
- supported source와 access policy 판정
- official API, user-provided artifact, public HTTP fetch adapter
- redirect, DNS, timeout, response size와 content type 제한
- SSRF 방어
- metadata, HTML, caption/body, media manifest 수집
- source coverage 상태
- access/fetch failure의 typed reason
- 수집된 artifact의 retention classification

## Does Not Own

- HTML에서 장소·이벤트 의미 추출
- OCR/LLM 결과의 business validation
- canonical place/event 판정
- 사용자 카드 저장 상태
- CAPTCHA 해결 또는 로그인 우회
- provider 정보를 public fact로 승격하는 결정

## Acquisition Order

```text
1. Official API or authorized share payload
2. User-provided screenshot, image, video or text
3. Public metadata or bounded public HTTP document
4. Authorized browser rendering when a feature spec explicitly permits it
5. User input fallback
```

앞 단계가 충분한 evidence를 제공하면 더 비싸거나 위험한 단계는 호출하지 않는다.

## Access Gate

수집 전에 다음을 판단한다.

```text
ACCESSIBLE
LOGIN_REQUIRED
PRIVATE
DELETED
REGION_RESTRICTED
CHALLENGE_REQUIRED
POLICY_BLOCKED
UNKNOWN
```

- `ACCESSIBLE`만 자동 수집 후보가 된다.
- `UNKNOWN`을 허용으로 간주하지 않는다.
- 로그인된 전용 계정이 있어도 자동 수집 권한이 생기는 것은 아니다.
- CAPTCHA, MFA 또는 challenge는 자동 해결하지 않는다.

## Browser Automation Boundary

Playwright는 다음 용도로만 사용할 수 있다.

- 이미 접근 권리가 확인된 동적 페이지 렌더링
- visible text, JSON-LD 또는 screenshot evidence 수집
- 공식 API가 제공한 허용 URL 보강

다음 용도로는 사용할 수 없다.

- API entitlement 대체
- login wall, CAPTCHA, private post 또는 region restriction 우회
- anti-bot 회피
- 다른 사용자의 기존 로컬 세션 무단 재사용

Feature spec은 계정 소유자, 세션 보관, rate limit, challenge 처리와 kill switch를 별도로 정해야 한다.

## Safe HTTP Fetch

초기 public HTML Preview의 최소 경계다.

- HTTP/HTTPS만 허용
- URL userinfo 거부
- loopback, private, link-local, multicast, reserved와 metadata IP 차단
- DNS resolution 결과와 redirect target을 매 단계 재검증
- redirect 횟수 제한
- connect/read/total timeout
- 압축 해제 후 response body 제한
- 허용 content type allowlist
- credential, cookie와 private header 전달 금지
- 원문 body를 일반 log에 기록하지 않음

구체 숫자는 feature spec에서 확정한다.

## Source Coverage Manifest

수집 성공 여부만으로 원본 전체를 봤다고 주장하지 않는다.

```ts
type SourceCoverage = {
  status: "FULL" | "PARTIAL" | "UNKNOWN" | "BLOCKED";
  documentCollected: boolean;
  captionCollected: boolean | null;
  mediaDiscovered: number | null;
  mediaCollected: number;
  videoDurationSeconds: number | null;
  sampledRanges: string[];
  omittedReasons: string[];
};
```

- bounded sampling은 `FULL`과 다르다.
- coverage가 `PARTIAL`, `UNKNOWN`, `BLOCKED`면 downstream이 자동 확정을 해서는 안 된다.
- map 검색 결과가 강해도 coverage 상태를 높이지 않는다.

## Failure Taxonomy

```text
INVALID_URL
UNSUPPORTED_SCHEME
UNSUPPORTED_SOURCE
BLOCKED_NETWORK_TARGET
LOGIN_REQUIRED
PRIVATE_CONTENT
DELETED_CONTENT
REGION_RESTRICTED
CHALLENGE_REQUIRED
POLICY_BLOCKED
REDIRECT_LIMIT_EXCEEDED
FETCH_TIMEOUT
RATE_LIMITED
RESPONSE_TOO_LARGE
UNSUPPORTED_CONTENT_TYPE
SOURCE_INCOMPLETE
UPSTREAM_UNAVAILABLE
```

## Retry and Fallback

| Failure | Retry | Fallback |
| --- | --- | --- |
| timeout/5xx | bounded retry | partial metadata or manual input |
| rate limit | retry-after 존중 | queue/review or later retry |
| login/private/policy | no automatic retry | user artifact or unsupported |
| CAPTCHA/challenge | no automated solution | human intervention or unsupported |
| oversized content | no same-policy retry | truncated/partial result |
| unsupported content type | no retry | upload or manual input |

Fallback은 access 제한을 우회하지 않는다.

## Retention and License Boundary

수집 가능 여부와 보존 가능 여부를 분리한다.

```text
call/read allowed
raw persistence allowed
derived field persistence allowed
display allowed
cache allowed and TTL
model input allowed
cross-provider combination allowed
```

권한이 확인되지 않은 provider/document payload는 request-local transient data로 취급한다.

## Handoff To AI Extraction

- normalized/final/canonical URL candidates
- Caption, Body, Visible Text channel handle와 channel별 collection/omission 상태를 보존한 CBT evidence bundle
- collected metadata and visible text handles
- media manifest and artifact handles
- Source Coverage Manifest
- access decision and policy version
- acquisition warnings and failure reasons
- collection timestamp

## Observability

- source type별 fetch success rate
- access status 분포
- redirect count
- bytes and duration
- timeout/rate-limit/error rate
- browser challenge rate
- coverage status 분포
- artifact retention classification

원문 body, cookie, credential, private caption과 OCR text는 일반 telemetry에 남기지 않는다.

## Spec Checklist

- 어떤 source와 access 상태를 지원하는가?
- fetch adapter의 우선순위가 정해졌는가?
- SSRF와 redirect 재검증이 AC에 있는가?
- timeout, body, media와 retry cap이 있는가?
- Source Coverage Manifest가 terminal decision까지 전달되는가?
- CBT에서 수집하지 못한 channel이 empty content로 바뀌지 않는가?
- Playwright가 권한 우회 수단이 아님이 명시됐는가?
- 수집·저장·외부 전송 권리가 각각 검토됐는가?
