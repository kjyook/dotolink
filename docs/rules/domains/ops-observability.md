# Domain: Ops & Observability

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

Ops & Observability는 각 도메인의 결과를 대신 결정하지 않고, 파이프라인이 얼마나 안전하고 정확하며 빠르고 비싼지 측정하고 운영자가 개입할 수 있게 한다.

## Owns

- domain event와 failure reason 관측
- extraction stage latency와 error rate
- external provider cost/quota/rate limit
- retry, fallback과 circuit-breaker 관측
- fixture/golden dataset과 regression report
- review queue workflow와 backlog
- policy/model/schema version별 비교
- alert, dashboard와 kill switch 요구사항

## Does Not Own

- extraction candidate 내용 결정
- canonical merge 알고리즘
- ranking 결과
- share authorization
- source 접근 권리 해석

## Telemetry Principles

1. 모든 외부 호출은 timeout, result, latency와 reason code를 남긴다.
2. 원문 input과 private payload 대신 hash/reference를 사용한다.
3. metric tag는 낮은 cardinality enum으로 제한한다.
4. stage failure와 final user outcome을 모두 추적한다.
5. fallback 성공률뿐 아니라 fallback 호출량·비용·latency를 함께 본다.
6. version 없는 AI/policy 결과를 비교하지 않는다.
7. 관측 불가능한 provider 호출은 production pipeline에 넣지 않는다.

## Extraction Event Shape

실제 schema는 feature spec에서 확정하지만 다음 정보를 추적할 수 있어야 한다.

```text
request/job ID
source/input hash
source type and access status
stage
result status
failure/reason code
schema/prompt/route/model/acquisition policy version
provider/model name when used
cache hit/miss/bypass
latency
estimated/actual cost
retry/fallback chain
coverage state
CBT channel coverage and omitted reason
user fallback or review outcome
```

금지 기본 telemetry:

- raw URL path/query
- caption/body/OCR 원문
- prompt에 포함된 private source
- user memo
- exact user location
- token, cookie와 credential

## Failure Categories

Reason code는 안정적인 category와 code를 사용한다.

```text
ACCESS
ACQUISITION
PARSING
PROBE
ENRICHMENT
VALIDATION
RESOLUTION
LICENSE
RESOURCE
DECISION
```

UI message와 운영 reason code를 같은 자유 문자열로 사용하지 않는다.

## Review Queue

다음은 자동 확정보다 review 또는 user fallback을 우선한다.

- source coverage incomplete/unknown
- place identity ambiguous
- 동일 상호 다지점 충돌
- evidence 없는 critical field
- 날짜·주소·가격·영업시간 충돌
- provider observation disagreement
- schema는 맞지만 business validation 실패
- policy/retention 권한 불명확
- 반복 fetch/enrichment 실패
- 사용자 오류 신고

Review decision은 원래 candidate와 policy version에 연결한다.

## Initial Fixture Quality Harness

첫 URL Preview는 대표성 있는 reproducible fixture set으로 baseline을 만든다. 구체적인 fixture 수와 구성 비율은 후속 feature spec이 정한다.

권장 구성:

- 정상 place 문서
- event/popup 문서
- partial/missing field
- metadata/본문 충돌
- 다중 후보
- redirect/canonical/duplicate
- invalid/unsupported/private-network target
- timeout/oversized/wrong content type
- manual fallback

필수 지표:

```text
schemaValidRate
fieldPrecisionOrAccuracy
fieldCoverage
complete/partial/needsInput/unsupported/failureRate
totalLatencyP50/P95
stageLatencyP50/P95
manualFallbackSuccessRate
nonNullFieldWithoutEvidenceCount
```

초기 fixture set은 production 자동 승격 안전성을 증명하지 않는다. 이 단계에서는 다음 품질·보안 조건을 관측하고, 구체적인 통과 기준은 후속 feature spec 또는 ADR에서 승인한다.

- accepted response가 승인된 schema를 만족하는지
- non-null 추출 field가 provenance를 가지는지
- invalid URL과 SSRF boundary가 구분되는지
- fixture runner failure가 crash 없이 보고되는지
- 자동 처리 실패 시 manual fallback 경로가 존재하는지

Field accuracy를 포함한 지표는 baseline으로 기록하고 후속 spec에서 release threshold를 승인한다.

## Live And Offline Test Separation

- CI는 외부 사이트에 의존하지 않는다.
- parser/contract test는 최소화·합성한 local fixture나 stub server를 사용한다.
- 실제 public URL smoke test는 opt-in이며 실행 범위와 retention을 검토한다.
- 외부 페이지가 바뀌었다고 golden fixture를 자동 overwrite하지 않는다.
- 저작권·개인정보가 포함된 원문 snapshot을 무기한 저장하지 않는다.

## Cost And Latency

- 모든 stage는 timeout과 호출 cap을 가진다.
- provider fallback은 budget 안에서만 실행한다.
- hard budget 초과를 값의 낮은 confidence로 숨기지 않는다.
- required verification이 budget 때문에 생략되면 partial/review로 보낸다.
- AI router는 avoid-call, cache, small-model, large-model 순으로 비용을 줄인다.

## Release Gates

### Preview/Baseline

- 계약과 보안 경계 통과
- partial/manual fallback 동작
- fixture report 생성

### Shadow/Review-only

- evidence structural coverage 측정과 승인 기준 충족
- access/license fail-closed
- incomplete/conflict auto-promotion 방지
- bounded retries and calls

### Limited Auto-promotion

별도 승인된 audited dataset, precision/recall confidence bound, critical false merge 허용 기준과 kill switch가 필요하다. 구체 threshold는 후속 feature spec 또는 ADR에서 확정하며 초기 fixture만으로 활성화하지 않는다.

## Handoffs

- 모든 도메인에서 event/reason/version을 받는다.
- AI Extraction에 quality regression과 threshold 근거를 제공한다.
- Place & Event Data에 review decision을 반환한다.
- 제품 도메인에는 SLA/품질 경보를 제공하되 business decision을 대신하지 않는다.

## Spec Checklist

- user outcome과 내부 stage를 모두 측정하는가?
- raw/private data를 telemetry에서 제외하는가?
- CBT coverage를 관측하되 caption/body/visible text 원문을 telemetry에 넣지 않는가?
- reason code가 stable enum인가?
- provider 비용·latency·fallback이 관측 가능한가?
- fixture와 live smoke test를 분리하는가?
- baseline metric과 release gate를 혼동하지 않는가?
- review queue와 kill switch 조건이 있는가?
