---
name: implement-from-spec
description: 승인된 PinPop spec 범위 안에서 main agent가 기능을 구현한다
---

# Implement From Spec

이 skill은 main agent가 직접 수행합니다. 구현용 subagent에 위임하지 않습니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

검사 재사용과 실제 실행 경계는 [SDD Policy Fixture Reuse](../../../docs/harness/sdd.md#policy-fixture-reuse)를 따릅니다.

## Check Execution Habits

- Evidence commit 전 source-only candidate의 `harness:check`는 Work gate가 아닙니다. 결과는 `phase=work-candidate`(Planned 일치 하나), `phase=small`, 다른 Approved spec의 Planned Path scope와 겹친 `found N`(N≠1) 실패 중 하나일 수 있습니다. 이 단계에서는 승인 targets와 변경에 맞는 개별 명령으로 피드백을 받고, Work gate `harness:check`는 evidence 뒤 실행합니다.
- 반복 실행은 `harness:check` 또는 `harness:scoped`로 합니다. 이 둘만 로컬 policy 결과를 저장·재사용합니다. 승인 target에 `harness`/`repository`가 있거나 no-marker Work·Closure이면 재사용하지 않습니다. 직접 `test-policy.sh`, `harness:quick`, `harness:full`과 CI는 매번 실행하고 저장하지 않습니다.
- 실패를 고친 뒤 같은 명령을 다시 실행합니다. Runner는 첫 실패 group에서 멈추지만 앞서 통과한 group의 기록은 남습니다. 재실행에서는 입력이 같은 통과 기록이 있는 group은 재사용되고 나머지 group(실패한 group 포함)은 실행됩니다. `scripts/harness/` runtime 파일을 고치면 모든 group의 입력이 바뀝니다.

## Work PR Start Gate

다음을 모두 확인합니다.

- `Status: Approved`
- `Approval: Approved`
- `Approved by`가 TODO가 아님
- `Approved at`이 TODO가 아님
- `Approval reference`가 TODO가 아님
- `Implementation Plan`이 완성되어 있고 현재 승인 범위와 일치함
- blocking open decision이 없음
- Approved spec이 trusted `develop`에 merge되어 있음
- 선택한 work item이 `Planned`이고 exact Approved spec ref, scope, AC와 dependency가 확정됨
- 선택한 work item이 `Superseded`가 아니며 frozen Superseded item은 branch에서 byte-identical함

하나라도 충족하지 않으면 구현을 시작하지 않습니다.

## Current-diff Evidence

Validation authority: current-diff-v2

Work evidence binding: exact comparison base V and current candidate

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

Main은 구현 중 필요한 focused feedback을 수행합니다. Work의 승인 row와 actual current-diff 하한 및 별도 integration AC를 지키며 모든 역할에 전체 suite를 일괄 재실행하지 않습니다. 한 invocation의 동일 command/install만 합치고 최종 local/CI `harness:check`는 final candidate에서 새 invocation으로 실행하며 그 안의 등록 policy fixture 동일 입력 재사용은 SDD를 따릅니다. No-marker Approved의 기존 explicit/full 의무와 completed evidence는 별도 material reapproval 전까지 보존합니다.

- Dispatcher가 계산한 comparison base `V`, frozen source별 diff, selected mode/profile과 실제 command 결과를 verifier에게 전달합니다.
- Base-existing legacy record는 수정하지 않고 scope, profile 또는 evidence authority로 사용하지 않습니다.
- Verifier evidence 뒤 source가 바뀌면 stale/reset transition을 만들지 않습니다. 미병합 branch에서 evidence commit을 버리고 최신 source 위에 verifier/reviewer chain을 다시 구성합니다.
- Endpoint `D`만 전진하고 `V`와 candidate가 같으면 evidence를 reset하지 않습니다. Rebase로 `V`가 바뀌면 현재 work만 다시 검증합니다.

## Work PR Steps

1. spec과 선택한 work item의 scope, non-goals, 계약, path scope, dependency와 담당 AC를 읽습니다.
2. 정확히 한 work item의 가장 작은 merge-safe vertical slice를 구현합니다.
3. Work item AC를 검증할 테스트를 추가합니다.
4. Approved Verification Plan이 요구하는 관련 검사를 실제 실행하고 dispatcher의 exact comparison base `V`와 선택 targets/명령/exit/count/duration을 기록 후보로 고정합니다. 최종 gate는 `harness:check`이며 explicit `harness:full` 의무는 유지합니다.
5. Spec/review와 다른 work item이 변경되지 않았는지 확인합니다. Top-level spec은 `Approved`로 유지합니다.
6. Work item은 아직 `Planned`로 둔 채 Approved contract, candidate implementation diff와 scoped verification 결과를 `verify-from-spec`의 Work PR Path로 전달합니다.
7. Pass이면 main agent가 verifier 근거, actor, 시각과 exact `Verification base ref: V`를 work item에 기록하고 initial `Implemented` snapshot을 commit합니다.
8. `contract` 또는 `high-risk` work는 그 committed verifier snapshot을 `review-from-spec`의 Work PR Path에 전달하고, Pass이면 main agent가 reviewer 근거를 같은 work item에 기록해 별도 또는 후속 commit으로 고정합니다.

Verifier 또는 reviewer의 최초 `Pass` transition 뒤 source나 해당 evidence tuple이 바뀌면 기존 evidence commit을 branch에서 제거하고 해당 단계를 다시 실행해 단 하나의 initial transition chain을 구성합니다.

구현 중 scope, contract, dependency, security/migration, 주요 AC·검증 전략 또는 rollback이 실질적으로 바뀌면 작업을 멈추고 spec을 `Ready`, `Approval: Pending`으로 되돌려 재승인받습니다. Scope, contract, AC와 risk를 바꾸지 않는 내부 구현 세부 조정은 현재 승인 범위에서 진행할 수 있습니다.

## Closure Preparation

1. [SDD Closure](../../../docs/harness/sdd.md#closure)에 따라 clean HEAD E와 Approved/live Implemented snapshot을 고정합니다.
2. Private `prepareClosure`의 literal commands와 승인된 별도 integration/manual 검사를 E에서 실행하며 전후 `assertPreparationIdentity`를 확인합니다.
3. E의 실제 결과를 독립 verifier/reviewer에게 전달합니다. 누락·실패·미확인 검사는 같은 E에서 보완하며 B 병합 때문에 기준을 바꾸지 않습니다.
4. 실제 Pass 뒤 기존 ref/actor/시각과 live Merged refs를 기록해 source-free Reviewed Closure를 완성합니다. Final `harness:check`는 현재 완료 문서 gate를 새로 실행합니다.

`high-risk`의 migration, deploy, credential 생성·회전, destructive 명령과 opt-in 없는 유료 provider 명령은 spec/work/closure PR에서 실행하지 않습니다. 다음 Terminal 절차 외에 아래 Paid work pilot 예외만 허용합니다. Reviewed merge 후 `docs/executions/<feature-slug>/<execution-id>.md`의 Approved record가 `develop`에 merge되고 `validate-executions.sh --require-merged-approved` gate를 통과한 뒤에만 실행합니다. Gate는 exact command를 출력만 하며 main agent가 별도로 실행합니다.

## Activated Dev CD

별도 activation 이후의 dev routine CD만 [SDD Dev Routine CD](../../../docs/harness/sdd.md#dev-routine-cd)의 좁은 successor를 따릅니다. Source Work/closure와 bootstrap·activation·controller/role/target/정책 변경은 기존 Terminal 절차를 유지하며, 이 adapter나 Work Pass는 배포를 활성화하지 않습니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Prepared review → trusted merge → exact human approval → Approved merge → candidate gate → register/run → terminal 결과 merge 순서를 지킵니다. 키는 gate 후에 읽고 actual account·장부·기한·cleanup을 supervisor로 강제합니다.
