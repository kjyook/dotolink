# ADR 0008: Branch Impact Projection Freshness

## Status

Superseded by ADR 0015

## Date

2026-08-12

## Context

ADR 0004는 canonical digest key와 work `Path scope`를 함께 freshness 경계로 사용합니다. 여러 PR이 함께 수정하는 `docs/architecture/current-state.md`, `.gitignore`, root package files 때문에 실제 contract가 변하지 않아도 넓은 scope overlap이 work 재검증과 closure replay를 반복시켰습니다.

## Decision

Approved Planned item은 digest opt-in과 `projected-v1`을 함께 선택해 mutation scope와 freshness projection을 분리할 수 있습니다. Projection은 `contract`, `verification`, `context`와 `full-file|git-tree`만 사용합니다. Committed verifier transition의 `Projected Evidence`는 A-frozen explicit projection과 shared defaults의 exact bijection이며 work HEAD, merge와 closure artifact까지 보존합니다.

완전히 설명된 non-target raw key에 한해 ADR 0004의 raw collision/entry/closure-overlap 판정을 projected decision으로 대체합니다. Actual changed path는 relevant endpoint와 first-parent edge history에서 정확히 한 effective projection에 덮여야 하고 materialization, global-control, attribute, instruction, manifest, topology와 post-evidence guard를 모두 통과해야 합니다. 하나라도 설명되지 않으면 기존 ADR 0004 gate를 유지합니다.

Activation `C` 이전의 open legacy/digest-only item에는 artifact 수정 없이 shared defaults만 분류하는 compatibility cohort를 적용합니다. V 이전 변화는 이미 검증된 입력이고 V 뒤 context는 refresh, verification은 trusted fixed profile revalidation입니다. Control scope, non-shared overlap, post-C approval과 material reapproval item은 compatibility에서 제외됩니다.

Lifecycle consumer는 semantic report와 decision/exit pair만 사용합니다. 모든 report를 install/dispatch 전에 확정하고 blocking aggregate는 application primitive를 실행하지 않습니다. Non-blocking report는 current-surface profile과 impact profile을 union·dedupe하며 Node profile의 frozen install은 invocation당 한 번입니다.

## Consequences

- 다른 PR이 mutation scope 파일을 수정했다는 사실만으로 전체 replan하지 않고 실제 projected contract/verification/context 영향에 따라 처리합니다.
- `current-state.md`와 `.gitignore` context-only 변화는 evidence를 다시 쓰지 않는 refresh이고 package/workspace manifest 변화는 필요한 profile만 재검증합니다.
- Explicit contract delta는 계속 material reapproval이며 selective completed-work carry-forward는 이 ADR의 범위가 아닙니다.
- ADR 0004의 readiness, exact topology, dependency, uncovered raw input, global-control과 post-evidence invariant는 유지됩니다.
