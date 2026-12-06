# Domain: AI Extraction

Status: Proposed

Implementation: Not present in the current codebase

## Purpose

AI Extraction은 수집된 metadata, 본문, 이미지, 영상과 사용자 입력에서 장소·이벤트 관련 evidence를 찾아 구조화된 초안 후보를 만드는 도메인이다.

이름에 AI가 포함되지만 모든 단계가 AI 호출인 것은 아니다. Deterministic parser, JSON-LD, OCR, model router, 지도 후보 조회와 web verification을 비용과 위험에 따라 선택적으로 조합한다.

AI Extraction의 결과는 정답이나 canonical place/event가 아니다. 사용자가 수정하거나 Place & Event Data가 검증하기 전의 draft candidate다.

## Owns

- metadata, JSON-LD와 visible text 해석
- OCR/STT 결과와 evidence locator
- 장소·이벤트 후보 구조화
- field-level confidence, source와 warning
- schema validation과 business validation
- completeness와 conflict 판정
- AI/model routing, prompt/schema/policy version
- 외부 장소 검색을 통한 candidate observation
- evidence bundle과 draft response 조립
- partial, user fallback, operator review routing
- fixture/golden dataset 기반 추출 품질 측정

## Does Not Own

- source 접근 권리 확대와 raw fetch 보안
- canonical place/event 생성·merge
- 지도 provider 값을 공용 fact로 승격하는 결정
- 사용자 개인 카드의 저장·방문·공유 상태
- 운영자 review의 최종 human decision
- provider license를 대신 해석하는 결정

## Core Vocabulary

### Evidence

특정 값을 지지하는 관찰 가능한 근거다.

```ts
type EvidenceRef = {
  type:
    | "INPUT_URL"
    | "JSON_LD"
    | "OPEN_GRAPH"
    | "VISIBLE_TEXT"
    | "OCR"
    | "SPEECH_TO_TEXT"
    | "MAP_OBSERVATION"
    | "OFFICIAL_WEB"
    | "USER_INPUT";
  locator: string | null;
  artifactRef: string | null;
  capturedAt: string;
};
```

### CBT Evidence Bundle

CBT는 `Caption`, `Body`, `Visible Text`의 약자로, Source Acquisition이 수집한 저비용 deterministic text evidence를 channel별로 보존한 bundle이다.

- caption, body, visible text를 하나의 평면 문자열로 섞지 않는다.
- 각 channel은 evidence locator, collection time, coverage와 omitted reason을 유지한다.
- 접근 차단·미제공·미수집을 빈 문자열이나 정보 없음으로 해석하지 않는다.
- CBT가 critical field에 충분한 evidence를 제공하면 OCR·AI를 실행하거나 Source Acquisition에 추가 browser enrichment를 요청하지 않을 수 있다.
- CBT는 confidence threshold, canonical fact, promotion gate 또는 access entitlement가 아니다.

### Draft Value

```ts
type DraftValue<T> = {
  value: T | null;
  confidence: number | null;
  sources: EvidenceRef[];
  warnings: string[];
};
```

- non-null extracted value는 evidence를 가져야 한다.
- confidence는 policy-versioned score이며 객관적 진실 확률이 아니다.
- 사용자 수정값은 `USER_INPUT`으로 구분하며 자동으로 public fact가 되지 않는다.

### Extraction Draft

원본에서 생성한 수정 가능한 후보 모음이다. 하나의 source에서 장소나 이벤트가 여러 개 나올 수 있다.

### Canonical Entity

Place & Event Data가 별도 identity resolution과 fact 검증을 거쳐 인정한 공용 장소·이벤트다. Extraction Draft와 같은 entity가 아니다.

## Pipeline Layers

```mermaid
flowchart TD
    A["Access and rights gate"] --> B["Source acquisition"]
    B --> C["Coverage manifest"]
    C --> D["Cheap deterministic extraction"]
    D --> E{"Critical fields sufficient?"}
    E -- "yes" --> H["Schema and business validation"]
    E -- "no" --> F["Rights-gated bounded enrichment"]
    F --> G["Targeted OCR/STT/AI extraction"]
    G --> H
    H --> I{"Identity or fact conflict?"}
    I -- "no" --> J["Editable extraction draft"]
    I -- "yes" --> K["Map/web candidate observations"]
    K --> L["Draft, user fallback or review"]
```

## Progressive Enrichment

저렴하고 명시적인 evidence를 먼저 사용한다.

1. URL, canonical URL, Open Graph와 metadata
2. JSON-LD와 semantic HTML
3. CBT fast path: caption/body/visible text를 channel별 coverage와 함께 평가
4. media discovery probe
5. 필요한 asset에만 OCR
6. speech가 중요할 때만 STT
7. structured AI extraction
8. identity 확인이 필요할 때 map candidate lookup
9. 충돌, 신규·팝업·freshness 확인이 필요할 때만 web verification

앞 단계가 충분하더라도 media-rich source의 숨은 장소 가능성을 검토해야 한다. 단, 현재 HTML Preview spec처럼 media 자체를 지원하지 않는 feature는 non-goal과 coverage 한계를 명시하면 된다.

## Media Probe Rule

미래 media-rich pipeline에서는 접근이 허용된 carousel/video에 bounded discovery probe를 적용한다.

```text
media-rich and processing allowed
  -> probe required
  -> COMPLETED | COMPLETED_TRUNCATED | BLOCKED_BY_ACCESS | FAILED
```

- `COMPLETED`만 자동 승격 후보가 될 수 있다.
- truncated, blocked, failed는 partial 또는 review로 보낸다.
- map unique result가 probe를 생략하게 해서는 안 된다.
- probe의 목표는 전체 추출이 아니라 보이지 않은 장소가 있을 위험을 찾는 것이다.

## Structured Output Rules

최소 후보 필드 방향:

```text
title
representative image
content/place/event type
place or event name
address and region hints
start/end/deadline
business hours
parking
price range
description
recommended visit time
```

실제 feature spec은 필요한 subset만 계약한다.

모든 accepted output은 machine-readable schema validation을 통과해야 한다. Schema가 맞아도 다음이면 business validation 실패다.

- evidence 없는 날짜·가격·예약·영업시간
- 시작일보다 빠른 종료일
- 장소명과 주소가 서로 다른 후보를 지지함
- coverage가 부족한데 완전 추출로 표시함
- provider 관측을 source truth로 표시함

## Confidence Policy

초기 deterministic baseline은 evidence type별 고정 band를 사용할 수 있다.

```text
typed structured data
  > explicit metadata
  > semantic visible text
  > bounded text pattern
  > inferred value
```

구체 숫자와 threshold는 feature spec과 fixture 결과로 확정한다.

다음 규칙은 공통이다.

- 높은 confidence가 evidence 누락을 보완하지 않는다.
- 서로 충돌하는 강한 evidence는 평균 내지 않고 conflict warning을 남긴다.
- 필드 confidence와 전체 result status를 분리한다.
- 사용자 입력은 추출 confidence가 아니라 provenance/verification status로 구분한다.

## Candidate Lookup And Cross-check

네이버·카카오 등 지도 provider 조회는 후보 보강이다.

- provider별 observation을 별도로 유지한다.
- 두 provider의 일치를 다수결 진실로 취급하지 않는다.
- 이름만 같을 때 지점을 merge하지 않는다.
- identity lock 전 서로 다른 provider의 필드를 합성하지 않는다.
- raw response와 provider field 보존은 license capability가 허용한 범위만 사용한다.

AI Extraction은 후보와 evidence bundle을 Place & Event Data로 넘기며 canonical merge는 수행하지 않는다.

## Model Router

초기에는 별도 microservice보다 application 내 pure policy module로 시작할 수 있다.

우선순위:

```text
AI call 생략
-> cache/reuse
-> deterministic parser
-> 작은 모델
-> 큰 모델 또는 fallback
-> human review
```

LLM에게 매 요청마다 어떤 LLM을 쓸지 결정하게 하지 않는다. Route는 versioned policy로 결정한다.

필수 version:

- schema version
- prompt version
- route policy version
- model policy version
- source enrichment policy version
- external lookup policy version

## Processing Status

상태는 pipeline 내부 stage와 사용자 결과 상태를 분리한다.

Stage 예:

```text
SOURCE_READY
METADATA_PARSED
MEDIA_PROBED
OCR_COMPLETED
STRUCTURED
SCHEMA_VALIDATED
BUSINESS_VALIDATED
CANDIDATES_CHECKED
```

사용자 결과 상태:

```text
COMPLETE
PARTIAL
NEEDS_USER_INPUT
NEEDS_OPERATOR_REVIEW
UNSUPPORTED
FAILED
```

## Failure And Fallback Matrix

| Condition | Default action |
| --- | --- |
| schema failure | one bounded repair or deterministic normalization |
| provider timeout/5xx | bounded fallback provider if policy permits |
| low confidence with evidence | partial draft and user review |
| evidence missing | do not emit confirmed value |
| multiple close candidates | user selection or operator review |
| source incomplete | partial/user input, not `NO_PLACE` |
| policy/access blocked | no provider bypass; unsupported/user artifact |
| budget exhausted | partial/review; required verification 생략 금지 |
| map/provider conflict | preserve observations and review |

## Initial URL Preview Boundary

현재 계획 중인 첫 spec은 아래 수직 슬라이스로 제한한다.

```text
public or authorized HTML URL
-> safe fetch
-> metadata/body/JSON-LD parse
-> deterministic candidate draft
-> schema validation
-> editable Web card
-> session-only storage
```

이 범위에서는 AI provider, Playwright, OCR/STT, map lookup, web search, DB와 async worker를 추가하지 않는다. 이들은 별도 승인 spec의 대상이다.

## Quality Evaluation

첫 baseline은 대표성 있는 reproducible fixture set으로 시작한다. 구체적인 fixture 수와 구성 비율은 후속 feature spec이 정한다.

필수 측정:

- schema-valid response rate
- field precision/coverage
- unsupported/partial/failure rate
- p50/p95 stage and total latency
- redirect/duplicate/invalid URL
- manual fallback success
- provenance 없는 non-null field 수

초기 fixture 수는 production auto-promotion 품질을 증명하지 않는다. 첫 sprint에서는 baseline과 regression harness를 만들고, 자동 승격은 더 큰 audited dataset과 별도 threshold가 필요하다.

## Privacy And Security

- prompt, caption, OCR 원문, 개인 memo와 위치를 일반 telemetry에 저장하지 않는다.
- private source를 외부 모델로 보내기 전에 consent, retention과 tenant isolation을 확인한다.
- model/provider cache key에 private scope와 모든 relevant policy version을 포함한다.
- cache는 source of truth가 아니다.
- credential 문제나 policy block을 다른 provider로 우회하지 않는다.

## Handoffs

### From Source Acquisition

- evidence/artifact handles
- CBT channel handles, coverage and omitted reasons
- access decision
- coverage manifest
- acquisition warnings
- collection policy version

### To Information Card

- editable draft fields
- per-field confidence/source/warning
- overall status
- next user action

### To Place & Event Data

- candidate list
- field evidence bundle
- provider observations
- identity ambiguity and conflict state

### To Ops & Observability

- stage latency and result status
- schema/business validation
- fallback/retry reason
- provider/model/policy versions
- cost and cache status

## Spec Checklist

- output이 draft임을 명시하는가?
- CBT channel을 평면화하지 않고 coverage/provenance를 보존하는가?
- 모든 non-null field가 evidence를 가지는가?
- confidence, coverage와 status를 서로 다른 축으로 관리하는가?
- source incomplete를 장소 없음으로 바꾸지 않는가?
- cheap path와 enrichment trigger가 결정론적인가?
- Playwright/OCR/AI/map/web의 호출 조건과 non-goal이 명확한가?
- provider observation과 canonical fact가 분리되는가?
- fallback이 privacy, access, budget을 우회하지 않는가?
- schema/prompt/route/model 정책 변경을 fixture로 비교할 수 있는가?
