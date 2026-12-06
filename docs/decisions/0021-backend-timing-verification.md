# ADR 0021: Backend regression and full timing execution

Status: Accepted
Date: 2026-09-09

## Context

Approved `backend-timing-verification`은 일반 Backend 검사에 내장된 720회 성능 측정 비용을 분리합니다. 일반 회귀를 기능별로 줄이거나 CI 결과 재사용·대기열 정책을 확장하지 않고, 실제 안전성 검사와 전체 측정의 실행 조건을 한 Work로 연결합니다.

## Decision

- `ProductionCompositionTimingReceiptTest`의 일반 경로에는 deterministic synthetic receipt validator 및 mutation rejection과 기존 `TimingHarness/runTimingBatch`를 쓰는 두 mode × six workloads × nominal profile × warmup 0/batch 1의 12-batch 실제 smoke를 둡니다. Terminal identity/cardinality, 실제 closed terminal class, trigger fired parity, 기존 A/G/K in-flight/request call cap과 cancellation/shutdown residual 0을 확인합니다. Synthetic 입력이나 smoke는 full receipt 또는 성능 비교 증거가 아닙니다.
- 기존 full entry, CLI, Gradle task와 명시적 benchmark recomputation은 유지합니다. Full timing은 warmup 5/measured 20, 두 mode × 18 cells, 36행/720 measured batches와 v4 schema/scale/digest, actual terminal/trigger, safety, 비율 및 non-claims를 보존합니다.
- Private `select-backend-timing.mjs`는 Approved spec R5의 exact file/trailing-slash root만 판정합니다. Extraction/modelinference/placeresolution/providerconcurrency production root, timing study/helper/resource, 지정 Apify fixture, Backend Gradle 입력과 selector 자체가 대상입니다. 새 composition dependency/helper/resource/build/runtime 입력을 도입하면 같은 승인 변경에서 목록과 선택 회귀를 정렬합니다. 범용 dependency 분석이나 public selector는 추가하지 않습니다.
- Backend 검사가 선택되면 frozen Work current union 또는 Closure E 준비의 verified live merge union에서 관련 입력을 찾아 기존 Backend 검사 뒤 `./backend/gradlew -p backend placeResolutionProviderScopedConcurrencyTimingReceipt --console=plain`을 한 번 추가합니다. Backend package aggregate를 repository aggregate로 확대하지 않으며 함께 선택된 다른 profile은 유지합니다. Add/edit/delete/rename-off old/new/mixed에 같은 판정을 적용합니다.
- Direct full/repository fallback은 full timing을 포함합니다. Quick은 application-none이고 spec-only/Backend 없는 control/app plan은 timing을 추가하지 않습니다. Backend target 선언만, 넓은 Path scope나 unrelated history는 실행 권위가 아닙니다. Work dispatcher와 Closure E preparation은 같은 판정과 literal command를 사용하며 새 history enumeration 없이 기존 control hash와 source identity, application ROOT 제거, fail-fast 및 command 중복 제거를 보존합니다.
- 이 successor는 ADR0015/0016/0020의 향후 일반 Backend baseline 책임만 보완합니다. No-marker Approved explicit command/actual full과 구체적인 timing 또는 benchmark recomputation 요구는 유지합니다. 일반 `be:check` 선언만으로 전체 측정을 영구 추가하지 않습니다. 기존 ADR, PP-155와 convergence의 Reviewed evidence, public target/mode/exit, workflow 및 외부 실행 승인 경계는 변경하지 않습니다.

## Consequences

무관한 Backend 변경은 일반 회귀와 빠른 실제 안전성 검사를 유지하면서 full timing을 생략합니다. 관련 변경은 전체 측정 비용을 계속 부담하고 Work의 final/CI 실행은 유지합니다. Closure는 고정 E에서 측정을 완료하고 source-free final에서 반복하지 않습니다. Nominal 소수 batch는 전체 timing의 통계적 성능·모든 profile을 증명하지 않습니다. 실제 일반 Backend와 full timing 시간은 구분해 기록하며 고정 속도 개선을 보장하지 않습니다.
