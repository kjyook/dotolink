# Domain: Input Sources

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Input Sources는 사용자가 PinPop에 전달한 링크, 텍스트, 이미지, 영상 또는 공유 payload를 안전하게 접수하고 원본의 소유자와 식별자를 정하는 도메인이다.

이 도메인은 입력을 이해하거나 장소를 확정하지 않는다. 입력을 잃지 않고 다음 단계가 처리할 수 있는 source reference로 만드는 것이 목표다.

## Owns

- URL, 텍스트, 이미지, 영상, share payload 접수
- 요청 사용자의 소유권 연결
- 입력 형식과 최소 validation
- original URL과 normalized URL의 구분
- source fingerprint와 같은 사용자 범위의 중복 신호
- 업로드 asset handle과 무결성 hash
- 입력 접수 결과와 Source Acquisition handoff
- 사용자가 직접 제공한 memo와 extraction input의 분리

## Does Not Own

- 외부 URL 접속과 redirect 처리
- HTML, caption, OCR 또는 영상 분석
- AI structured output
- 장소·이벤트 canonical merge
- 사용자의 저장 카드·방문·공유 상태
- 외부 provider의 저장 또는 사용 권한 판단

## Vocabulary

### Submitted Input

사용자가 요청에서 직접 보낸 값이다. URL 요청이라면 원문 문자열을 의미한다.

### Raw Source Reference

후속 단계가 원본을 식별할 수 있는 reference다. DB가 없는 초기 검증에서는 request-scoped value일 수 있고, 영구 ingestion을 도입한 뒤에는 stable source ID가 될 수 있다.

### Source Fingerprint

동일한 입력을 반복 처리하는지 판단하는 hash다. fingerprint가 같다는 이유만으로 서로 다른 사용자의 private source를 합치면 안 된다.

## Proposed Input Types

```text
URL
TEXT
IMAGE
VIDEO
SHARE_PAYLOAD
```

활성 feature spec은 실제로 지원하는 type만 명시한다. 현재 정보 추출 Preview의 첫 범위는 URL 하나다.

## Business Rules

1. 사용자 소유권은 request body의 `userId`가 아니라 인증 principal에서 결정한다.
2. original input은 normalized representation과 분리한다.
3. 같은 URL 재입력은 사용자 행동으로는 별도 요청일 수 있지만, 처리 비용은 재사용할 수 있다.
4. 중복 판단은 canonical place 중복 판단과 다르다.
5. private 입력의 fingerprint와 asset은 다른 사용자와 공유 cache에 사용하지 않는다.
6. URL 수집에 실패해도 사용자가 입력한 URL과 manual fallback 진입점은 유지한다.
7. 원본 보존 기간과 삭제 정책은 persistence를 도입하는 feature spec에서 확정한다.

## Initial Preview Boundary

초기 URL Preview에서는 DB와 queue가 없으므로 다음 형태를 사용한다.

```text
URL request
  -> syntax validation
  -> request-scoped source reference
  -> Source Acquisition
```

- 영구 `raw_sources` entity를 만들지 않는다.
- 브라우저에 원문 HTML을 저장하지 않는다.
- `sessionStorage`에는 사용자가 검토하는 정규화된 draft만 저장한다.

## Duplicate Semantics

다음 값을 구분한다.

- `originalUrl`: 사용자가 입력한 값
- `normalizedUrl`: fragment와 승인된 tracking parameter를 정리한 값
- `finalUrl`: HTTP redirect가 종료된 값
- `canonicalUrl`: 문서가 선언한 canonical URL 후보

동일성 판단은 사용 목적에 따라 다르다.

- request dedupe: normalized URL
- fetch reuse: final URL과 freshness policy
- content identity: canonical URL과 content fingerprint
- place identity: Place & Event Data의 별도 resolver

## Failure and Fallback

| Condition | Result |
| --- | --- |
| 빈 입력 | validation error |
| URL 문법 오류 | `INVALID_URL` |
| 지원하지 않는 입력 형식 | `UNSUPPORTED_INPUT_TYPE` |
| 중복 URL | 기존 request를 반환하지 않고 duplicate signal 제공 가능 |
| acquisition 실패 | submitted input을 유지하고 manual fallback 제공 |
| private asset 권한 없음 | `PERMISSION_DENIED` |

## Privacy and Security

- raw input, memo, asset URL과 사용자 위치를 기본 application log에 기록하지 않는다.
- asset 접근은 소유자 또는 명시적으로 허용된 share context로 제한한다.
- private source는 외부 AI/provider로 보내기 전에 별도 consent와 processing policy를 통과해야 한다.
- source hash는 원문을 복구하기 어려운 방식으로 생성하고 tenant/user cache scope를 포함한다.

## Handoffs

### To Source Acquisition

- submitted input
- input type
- ownership context
- source fingerprint or request ID
- privacy classification

### To Information Card

- 사용자가 직접 작성한 memo
- draft session association

## Observability

- input accepted/rejected count
- input type distribution
- duplicate signal rate
- validation failure code
- request-to-acquisition handoff latency

Telemetry에는 원문 URL 전체 대신 승인된 host 또는 hash를 사용한다.

## Spec Checklist

- 지원 입력 type이 닫힌 목록으로 정의됐는가?
- original, normalized, final, canonical URL을 구분하는가?
- 사용자 소유권을 principal에서 결정하는가?
- 중복 입력과 동일 장소를 혼동하지 않는가?
- 실패 후 manual fallback을 잃지 않는가?
- raw source 보존·삭제·외부 전송 정책이 필요한 범위만큼 정의됐는가?
