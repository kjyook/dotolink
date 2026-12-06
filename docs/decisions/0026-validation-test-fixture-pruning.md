# ADR 0026: Validation test and fixture pruning

Status: Accepted
Date: 2026-09-15

## Context

Approved `validation-test-fixture-pruning`은 일반 Backend 검증에 포함된 actual wall-clock smoke와 Harness가 자동 추가하던 standalone full timing, 그리고 같은 판정을 반복하는 synthetic fixture 비용을 줄입니다. 제품 계약, current-candidate 안전성, 고유 negative와 명시적으로 승인된 timing/benchmark 실행 권위는 유지해야 합니다.

## Decision

- 일반 `be:test`/`be:check`의 `ProductionCompositionTimingReceiptTest`는 deterministic synthetic receipt structure, digest, cardinality와 mutation rejection만 실행합니다. Actual two-mode × six-workload nominal smoke와 test-local assertion helper는 제거합니다.
- Private `select-backend-timing.mjs`, `backendTiming` plan/flag와 Work·Closure·direct-full·repository automatic timing routing을 제거합니다. Backend profile과 repository aggregate는 각자의 기존 application baseline만 실행합니다.
- Existing `placeResolutionProviderScopedConcurrencyTimingReceipt` Gradle task, timing CLI, v4 receipt schema/resources, PP-154 study engine과 canonical benchmark artifact는 유지합니다. Approved spec/work/execution이 literal timing 또는 benchmark command를 별도로 요구하면 그 단계에서 명시적으로 실행하며, generic Harness가 경로나 profile만으로 추론하지 않습니다.
- Domain Review compatibility는 exact six-row pairwise set `Draft/none/absent/new`, `Draft/affected/notes/existing`, `Ready/none/notes/existing`, `Ready/affected/absent/new`, `Approved/none/absent/existing`, `Approved/affected/notes/new`로 검증합니다. Raw HTML wrapper는 representative `details` 하나로 줄이고 comment/fence boundary와 서로 다른 semantic negative는 유지합니다.
- Source-free Closure의 Shared/Frontend/Backend/timing/Harness historical application·policy non-replay와 merge diff exact-once는 five-Work fixture 하나에서 검증합니다. 여덟 path-to-policy preparation mapping은 각각 유지하되 같은 final no-historical-policy dispatch는 multi-Work fixture 하나로 검증하고 normal/CI parity를 유지합니다.
- Public `quick|scoped|full|check`, mode/exit, canonical 12 policy group, current-diff datasets, lifecycle/scope/secret/content/parity, policy selection/reuse, source/control identity와 application profile의 의미는 유지합니다.

## Consequences

일반 Backend 검사와 repository Harness는 실제 wall-clock timing을 자동 실행하지 않습니다. 성능·production composition을 확인해야 하는 Approved 작업은 preserved explicit command를 선택해야 하며, synthetic validator 성공을 실제 timing 또는 성능 증거로 확대하지 않습니다.

이 ADR은 [ADR 0021](0021-backend-timing-verification.md)의 ordinary actual 12-batch smoke와 path-driven automatic full-timing selection 조항만 forward-supersede합니다. [ADR 0023](0023-harness-validation-reuse.md), fixture 정리 spec과 앱/policy 분리 spec의 current-candidate·CI·explicit/legacy·integration 경계는 보존하되 동일 판정을 phase-global fixture에서 반복해야 한다는 해석은 이 pairwise·multi-Work 계약이 대체합니다. Completed evidence와 Reviewed historical artifact는 변경하지 않습니다.
