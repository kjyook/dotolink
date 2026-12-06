---
name: review-from-spec
description: PinPop contract와 high-risk 구현 또는 execution record를 독립 reviewer가 검토한다
---

# Review From Spec

`contract`, `high-risk`, 또는 사용자가 명시적으로 독립 review를 요청한 변경에서 사용합니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

Validation authority: current-diff-v2

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

Reviewer는 Work의 current candidate와 Closure의 E에서 승인 검사·actual 하한·별도 통합검사와 실제 로그의 충분성을 확인합니다. 필요한 gap만 같은 기준에서 보완합니다. Closure final은 [SDD](../../../docs/harness/sdd.md#closure)의 완료 문서 gate이며 실행 사실의 자동 증명이 아닙니다.

Reviewer는 exact Approved ref, comparison base `V`, frozen current diff와 실제 검증 결과를 검토합니다. Base-existing legacy metadata는 active authority로 해석하지 않습니다.

검사 재사용과 실제 실행 경계는 [SDD Policy Fixture Reuse](../../../docs/harness/sdd.md#policy-fixture-reuse)를 따릅니다.

## Work PR Path

1. exact Approved ref, spec, work item, current diff와 work verifier 결과를 읽습니다.
2. `docs/harness/roles/reviewer.md`를 읽습니다.
3. `pinpop-reviewer`에게 scope, contract, risk와 work PR에서 opt-in pilot 외의 외부 상태 command가 실행되지 않았는지 독립 검토를 요청합니다.
4. Main agent가 actor, 시각, 근거와 finding을 work item의 `Review Results`와 PR에 기록하며 `review.md`와 top-level spec metadata는 수정하지 않습니다.
5. Blocking finding이 있으면 work PR을 merge하지 않습니다.

## Closure Path

1. Approved snapshot, 모든 live work merge ref, frozen Superseded artifact, aggregate Implementation ref, 전체 verifier 결과를 읽습니다.
2. `pinpop-reviewer`에게 tracked 파일을 수정하지 않는 aggregate 독립 검토와 근거 반환을 요청합니다.
3. Main agent가 반환된 근거를 바탕으로 `docs/specs/templates/review.template.md` 형식의 `review.md`를 작성합니다.
4. 통과 시 main agent가 review 문서의 `Status: Complete`, `Result: Pass`, reviewer, 시각, 기준 implementation ref를 채웁니다.
5. Blocking finding이 있으면 spec을 `Reviewed`로 바꾸지 않습니다.
6. Finding이 해결되고 spec, work item과 review metadata가 완성된 후에만 closure에서 `Reviewed`로 바꿉니다.

## High-Risk Execution Review

Prepared record의 command review에서는 다음을 수행합니다.

1. Referenced Reviewed spec과 target, scope, exact command, rollback, verification, secret boundary를 검토합니다.
2. `pinpop-reviewer`의 독립 근거를 받은 뒤 main agent가 `Command reviewed by`, `Command reviewed at`, `Command review reference`를 record에 기록합니다.
3. Record를 `Prepared`, `Execution approval: Pending`으로 유지해 first-parent commit으로 고정합니다.
4. Commit으로 고정된 exact snapshot을 human execution approver에게 보여주고 승인을 받기 전에 멈춥니다.
5. Human approver와 command reviewer를 분리하고, reviewed field를 바꾸지 않은 `Approved` record가 `develop`에 merge되기 전에는 실행 가능 판정을 내리거나 command를 실행하지 않습니다.

Terminal result review에서는 `pinpop-reviewer`에게 live-Merged/frozen-Superseded snapshot, approved record snapshot, immutable field, terminal evidence 및 external-state impact의 독립 검토를 요청하고 결과를 PR에 남깁니다. Referenced spec이나 기존 `review.md`는 수정하지 않습니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Pilot command review는 Approved/Planned B/C, exact runner/adapter/artifact, 기존 zero-call 계약 비충돌, 실제 account 확인·provider 사용 허가·retention·공통 예산·만료/UNKNOWN을 확인합니다. Prepared를 trusted develop에 고정한 뒤 그 snapshot을 human이 승인합니다.
