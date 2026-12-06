---
name: plan-feature
description: PinPop 변경을 분류하고 spec이 필요한 작업을 구현 가능한 Ready 상태로 준비한다
---

# Plan Feature

비사소한 변경을 계획할 때 사용합니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

Validation authority: current-diff-v2

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

Planner는 Verification Plan의 closed target table에 모든 live Work와 closure row 하나를 계획합니다. Target은 actual 하한에 추가되며 `none`으로 축소하지 않습니다. 앱·패키지 baseline에 포함되지 않는 integration/manual AC를 명시합니다. 새 Ready/approval과 material reapproval은 완전한 선언을 필요로 하고 no-marker의 필수 검사는 Work 또는 Closure E 검증 단계에서 보존합니다.

추가 target의 기본값은 `none`입니다. `harness`/`repository` 또는 별도 전체 명령을 추가하려면 실제 추가 소비자, 자동 선택으로 부족한 이유와 실행 단계를 Verification Plan에 기록합니다. 미등록 경로·설정은 전체 검사로 우회하지 않고 exact mapping과 회귀를 같은 승인 범위에서 등록합니다. 기존 과한 전체 의무는 해당 활성 feature의 개별 material reapproval로 축소하며 completed evidence는 보존합니다.

Policy fixture는 actual current/verified merged-Work union의 closed mapping이 자동 선택합니다. `harness` target은 추가 전체 fixture 회귀를 승인하려는 경우에만 선언하며 단지 automatic full depth/inferred harness 하한을 반복하려고 추가하지 않습니다. 명시적 `repository` target, direct full과 legacy full 의무도 보존합니다. 별도 full policy 또는 integration/manual 검사는 명시적으로 계획하며 해당 검증 단계에서 실제 근거를 확인합니다.

1. `docs/harness/sdd.md`의 Change Classes로 먼저 분류합니다. Small이면 이 spec planning 절차를 적용하지 않고 Main이 변경과 실제 검증을 수행합니다.
2. `docs/harness/roles/planner.md`를 읽습니다.
3. 모든 spec-gated planning에서 `docs/rules/domains/README.md`를 읽고 canonical affected domain을 식별합니다. Affected domain이 없으면 README 검토를 유지하고 `none`의 구체적 이유를 준비합니다.
4. Affected domain의 `docs/rules/domains/<domain-slug>.md`에서 Owns, Does Not Own, invariant와 handoff를 읽습니다.
5. Spec-gated 변경의 class와 surface 하한을 SDD에 따라 확정합니다.
6. 관련 current-state, surface rule, 기존 spec과 코드를 읽습니다.
7. 새 `feature`, `contract`, `high-risk` planning flow라면 활성 spec의 존재나 완성도와 관계없이 `pinpop-planner`를 호출합니다.
8. Planner가 활성 spec이 충분한 경우에도 현재 revision의 `Implementation Plan`을 생성했는지 확인합니다.
9. Planner가 affected domains, exact Domain Reference path, `source -> target` handoff 또는 구체적 비영향 이유, deviation과 CBT 영향을 반환했는지 확인합니다.
10. Planner가 예상 모듈·파일, 구현 순서, 계약 영향, 검증 방법, 위험과 rollback을 포함한 구현 계획을 반환했는지 확인합니다.
11. Planner가 구현을 stable work ID, surface, canonical path scope, AC mapping, dependency, merge-safety와 scoped verification을 가진 one-or-more work item으로 나눴는지 확인합니다.
12. Main agent가 domain alignment를 `## Domain Impact`에, 계획을 spec의 canonical section에 기록합니다. Initial planning의 `work-items/<work-id>.md`는 모두 `Planned`로 준비하고, material reapproval에서는 completed artifact를 reset하지 않으며 no-lineage base-Planned item만 live `Planned` 또는 terminal `Superseded`로 분류합니다.
13. spec과 work item의 blocking decision이 해결됐는지 확인합니다.
14. 구현자가 추가 계약을 발명하지 않아도 될 때만 `Ready`로 전환합니다.
15. `Ready`의 approval, implementation ref, review, verification과 work evidence가 canonical `TODO`/`Pending` 상태인지 확인합니다.
16. 사용자에게 domain alignment, `Implementation Plan`과 work decomposition을 요약해 보여주고 구현을 멈춥니다.
17. 사용자의 명시적 승인 없이 approval metadata를 채우거나 구현을 시작하지 않습니다.
18. 승인 후 initial spec PR은 Planned work item만, material reapproval spec PR은 Planned/Superseded snapshot만 포함하며 source를 섞지 않습니다.

Domain reviewer 배정이나 별도 Pass를 요청하지 않습니다. `## Domain Review`는 Domain Impact와 Implementation Plan 사이의 선택적 참고 기록이며 승인 권위가 없습니다. 과거 기록을 새 domain 승인 요청의 근거로 사용하지 않고 기존 Approved snapshot의 유무·본문은 Work/Closure에서 보존합니다. 개별 Approved feature의 명시적인 추가 검증 의무는 해당 feature의 material reapproval로만 변경합니다.

이미 Planner가 생성한 계획이 그대로 유지되는 `Ready` 또는 `Approved` 작업의 단순 재개는 새 planning flow가 아니므로 Planner를 다시 호출하지 않습니다. Material plan change가 발생하면 Planner를 다시 호출해 변경된 계획을 생성하고 사용자에게 재승인받습니다. Completed lineage가 없는 불필요한 item만 Superseded로 종결합니다.

검사 재사용과 실제 실행 경계는 [SDD Policy Fixture Reuse](../../../docs/harness/sdd.md#policy-fixture-reuse)를 따릅니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

실제 호출을 소유하는 Work만 Requirements의 sorted-unique `Paid pilot work items`에 선언합니다. 누락/none은 허용이 아니며 기존 zero-call 계약 변경은 material reapproval입니다.
