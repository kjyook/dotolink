# ADR 0003: Work Item Lifecycle Flexibility

## Status

Accepted

ADR 0015가 이 결정의 Scope Amendment authorization, append-only grant와 amendment-driven revalidation 조항만 supersede합니다. Closure-only AC, `Planned -> Implemented -> Merged`, eligible `Superseded`와 closure/execution snapshot 규칙은 계속 유효합니다.

## Date

2026-07-26

## Context

PinPop의 기존 work-item lifecycle은 승인 당시의 모든 item이 실제 work PR과 merge ref를 갖는다고 가정했다. Material reapproval에서 아직 구현하지 않은 item이 불필요해져도 이를 명시적으로 종결할 수 없었고, 여러 work merge를 합친 closure에서만 검증 가능한 acceptance criterion도 개별 item에 억지로 배정해야 했다.

구현 중 발견된 작은 exact-path 누락은 전체 spec reapproval을 요구하기에는 비용이 크지만, 승인된 `Path scope`를 조용히 수정하면 원래 계약과 human authorization의 경계가 사라진다. 종결 상태와 경량 scope 보완 모두 Git history에서 감사 가능하고 fail-closed여야 한다.

## Decision

- 일반 acceptance criterion은 live work item에 배정한다. Integrated closure base에서만 검증 가능한 criterion은 `(closure)` marker를 사용하고 per-work coverage에서 제외하되 closure의 checkbox와 Verification Review에서 반드시 검증한다. Spec에는 최소 하나의 일반 criterion이 있어야 한다.
- 승인 후 발견된 작은 exact-path 누락은 `Implemented` 또는 `Merged` item의 canonical `## Scope Amendments`에 기록한다. 각 grant는 exact path, concrete reason, parent spec approver와 canonical GitHub PR authorization URL, canonical UTC 시각을 사용하며 first-parent history 끝에만 append한다.
- Harness, lifecycle, agent, rule, decision, execution, spec artifact, dependency-control 파일과 Gradle wrapper 같은 control boundary는 Scope Amendment로 승인할 수 없다. Amendment는 원래 static contract를 바꾸지 않으며 verifier evidence 뒤 추가되면 재검증이 필요하다.
- Live work lifecycle은 `Planned -> Implemented -> Merged`를 유지한다.
- Material reapproval spec PR에서는 completed first-parent lineage가 없는 base-`Planned` item만 `Planned -> Superseded`로 종결할 수 있다. Completed lineage가 있는 item은 Planned source work 또는 evidence-only revalidation 경로를 사용한다.
- Superseded item은 Planned의 canonical placeholder를 유지하고 final `## Supersession` section에 concrete reason, 같은 reapproval PR의 Approval reference와 canonical UTC 시각을 기록한다. Timestamp는 새 spec approval보다 빠를 수 없다.
- Superseded transition은 Status와 final Supersession section 외의 normalized bytes가 base blob과 같아야 한다. Transition 뒤 file과 metadata는 모든 후속 PR에서 immutable하며 revive, delete, rename 또는 evidence rewrite를 허용하지 않는다.
- Superseded item은 parent surface와 AC mapping 및 AC coverage에서 제외한다. 다른 live item이 빠진 일반 AC를 승계해야 하고 live item은 Superseded item에 의존할 수 없다. Frozen Superseded item은 기존 live dependency를 유지할 수 있다.
- Initial spec PR은 모든 item을 Planned로 고정한다. Material reapproval spec PR은 Planned와 Superseded snapshot을 고정한다. Closure와 execution snapshot은 적어도 하나의 live Merged item과 모든 frozen Superseded item을 정확히 보존한다.
- 이 결정은 ADR 0001의 work item lifecycle 및 모든 item에 merge ref를 요구하는 결정을 부분 대체한다. ADR 0001의 PR topology, main-agent 구현 소유권, verification, review와 high-risk execution 경계는 그대로 유지한다.

## Consequences

- 불필요해진 미구현 item을 삭제하거나 가짜 merge evidence를 만들지 않고 승인된 이유와 시각을 남겨 종결할 수 있다.
- Closure와 execution consumer는 Merged-only 집합이 아니라 live-Merged와 frozen-Superseded terminal snapshot을 처리해야 한다.
- AC 승계, dependency 방향, normalized-byte freeze와 최소 live-item 검사가 추가돼 material reapproval validator와 fixture가 복잡해진다.
- Closure-only criterion과 append-only Scope Amendment는 재계획 비용을 줄이면서 aggregate 검증과 human authorization evidence를 유지한다.
- Superseded는 되돌릴 수 없으므로 다시 필요한 작업은 새 live item과 material reapproval로 계획해야 한다.
