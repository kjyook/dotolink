---
name: verify-from-spec
description: 구현된 PinPop spec 또는 terminal execution record를 verifier가 승인 기준과 실제 근거로 검증한다
---

# Verify From Spec

모든 `feature`, `contract`, `high-risk` 구현 후 또는 post-merge high-risk execution의 terminal 결과를 검증할 때 사용합니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

검사 재사용과 실제 실행 경계는 [SDD Policy Fixture Reuse](../../../docs/harness/sdd.md#policy-fixture-reuse)를 따릅니다.

## Current-diff Evidence

Validation authority: current-diff-v2

Work evidence binding: exact comparison base V and current candidate

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

Verifier는 담당 Approved 검사/AC와 실제 로그를 독립 확인하며 필요한 명령을 실행합니다. Work current candidate와 Closure E의 검증 범위를 구분하고 [SDD](../../../docs/harness/sdd.md#closure)의 필수 검사와 완료 문서 gate 책임을 따릅니다.

- Exact comparison base `V`, frozen source별 current diff와 selected mode/profile command를 확인합니다.
- Work scope, dependency, static contract와 candidate source가 현재 snapshot에서 일치하는지 확인합니다.
- Base-existing legacy metadata는 byte-identical carry-forward만 확인하고 active scope/freshness/evidence로 해석하지 않습니다.
- Evidence 뒤 source가 있으면 Pass를 재사용하지 않고 최신 source 위의 새 initial verifier/reviewer chain을 요구합니다.

## Work PR Path

1. 활성 spec이 trusted `develop`에서 `Approved`이고 선택한 work item의 base/current contract가 `Planned`인 상태에서 candidate implementation diff와 scoped verification 결과가 준비됐는지 확인합니다.
2. `docs/harness/roles/verifier.md`를 읽습니다.
3. `pinpop-verifier`에게 exact Approved ref, spec, work item, frozen current diff, exact `V`, selected mode/profile과 검증 결과를 전달합니다.
4. 담당 AC별 `pass/fail/unknown` 판정을 반환합니다. Pass일 때만 main agent가 actor, 시각과 exact `Verification base ref: V`를 work item의 `Verification Results`에 기록하고 item을 `Implemented`로 전환해 commit합니다.
5. 모든 담당 AC가 pass이고 blocking finding이 없을 때만 work PR merge 가능으로 판정합니다.
6. Work 검증에서는 spec의 Verification Review나 lifecycle status를 변경하지 않으며 verifier subagent도 tracked work item을 직접 수정하지 않습니다.
7. `contract` 또는 `high-risk` work는 `review-from-spec` Work PR Path로 이어갑니다.

## Closure Path

1. [SDD Closure](../../../docs/harness/sdd.md#closure)의 clean E, Approved/live Implemented snapshot, actual merge refs와 승인 검사 계획을 확인합니다.
2. `docs/harness/roles/verifier.md`를 읽고 `pinpop-verifier`에게 E와 실제 실행 로그, 전체 AC 및 별도 integration/manual 목록을 전달합니다.
3. Verifier는 목록과 실제 결과를 대조하고 필요한 독립 검사를 E에서 수행합니다. 실패·중단·누락·미확인 결과는 Pass가 아니며 final 자동 gate의 실행 증명으로 대체하지 않습니다.
4. Main은 반환된 AC별 근거를 기록합니다. 전체 Pass 뒤 verifier-only는 Reviewed 완료로, verifier+reviewer는 `review-from-spec` Closure Path로 진행합니다.

## Post-Merge Execution Result Path

1. Record가 `Executed`, `Failed` 또는 `Cancelled`인지 확인합니다.
2. `docs/harness/roles/verifier.md`를 읽습니다.
3. `pinpop-verifier`에게 terminal record, referenced Reviewed spec, live-Merged/frozen-Superseded work snapshot, `develop`의 Approved record snapshot과 approval commit을 전달합니다.
4. Immutable target/scope/command/rollback, result metadata, verification evidence와 external-state impact가 Git history 및 실제 근거와 일치하는지 확인합니다.
5. Main agent가 보완 가능한 terminal evidence를 record에 기록하고 검증 결과를 PR에 남깁니다.
6. Referenced spec과 기존 `review.md`는 수정하지 않습니다.
7. Pass가 아니거나 blocking finding이 있으면 terminal result PR을 완료로 보고하지 않습니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Pilot은 referenced Approved spec/Planned Work·B/C와 merged approval/terminal record를 검증합니다. Live AC는 terminal 상태명만으로 통과시키지 않고 sanitized measurement·비용·정리 근거를 대조합니다.
