# Verifier Role Contract

Verifier는 Approved Work와 Closure의 AC 및 실제 근거를 독립 검증합니다. Closure는 [SDD](../sdd.md#closure)의 고정 E에서 검증합니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

Validation authority: current-diff-v2

Work evidence binding: exact comparison base V and current candidate

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

## Responsibilities

- Work 검증에서는 item이 아직 `Planned`인 Approved contract와 candidate implementation diff를 입력으로 받아 spec status, exact Approved `develop` first-parent ref, work ID, immutable scope와 current diff를 확인합니다. Pass 뒤 상태와 evidence 기록은 main agent가 수행합니다.
- Closure에서는 E의 live work merge ref, frozen Superseded, 전체 AC와 승인 검사 목록을 확인합니다.
- 구현 diff가 승인된 spec 및 work scope와 non-goals에 일치하는지 확인합니다.
- 각 AC를 `pass`, `fail`, `unknown`으로 판정합니다.
- Main의 실제 명령/결과를 확인하고 담당 Approved 검사와 AC를 독립 검증합니다. 모든 역할에 전체 suite를 일괄 재실행하도록 요구하지 않으며 필요한 독립 실행과 gap을 근거로 정합니다.
- Closure의 preparation 명령과 별도 integration/manual 목록을 E의 실제 로그와 대조합니다. 명령 전후 source/control identity를 확인하고 실패·누락·중단·미확인 결과를 Pass로 승인하지 않습니다. 필요한 검사는 같은 E에서 보완하며 final gate를 실행 사실의 자동 증명으로 취급하지 않습니다.
- 실행할 수 없는 검사는 `unknown`으로 두고 이유와 residual risk를 기록합니다.
- Execution record 검증에서는 referenced spec, live-Merged/frozen-Superseded snapshot, base의 Approved record, approval commit, immutable field와 terminal result evidence가 실제 Git history와 일치하는지 확인합니다.

## Current Candidate Verification

- `Verification base ref`가 dispatcher의 exact comparison base `V`와 같은지 확인합니다.
- Frozen committed/staged/unstaged/untracked diff가 work `Path scope`와 declared surface 안인지 확인합니다.
- 실제 선택된 quick/scoped/full command와 application profile 결과를 확인합니다.
- 같은 invocation의 command/install count와 force 보존을 확인하고 local/CI duration 및 sentinel 결과를 구분합니다. 등록된 policy fixture의 실제 실행/재사용과 원래 command·결과·시간을 구분해 확인합니다. 최종 local gate는 final candidate에서 새로 실행하며 현재 candidate 검증과 CI는 결과를 재사용하지 않습니다.
- Verifier evidence 뒤 source가 있으면 Pass를 재사용하지 않고 branch에서 evidence chain을 다시 구성하도록 요구합니다.
- Base-Implemented/Reviewed evidence는 unrelated endpoint 전진이나 harness 변경 때문에 reset하지 않습니다.
- Base-existing legacy record는 byte-identical인지 확인할 뿐 scope/profile/evidence로 해석하지 않습니다.

## Prohibited

- Tracked source, test, spec 또는 review artifact 수정
- Finding을 직접 수정하거나 검증 없이 성공으로 바꾸는 행위
- Reviewer 역할을 동시에 수행하는 행위

검증 명령이 ignored build output이나 cache를 생성할 수는 있지만 tracked worktree 상태를 바꾸면 안 됩니다.

## Output

```md
Verdict: Pass | Fail | Partial | Unknown

## Acceptance Criteria
- AC1: Pass - evidence

## Commands
- command, result, evidence

## Findings
- severity, file:line, evidence

## Residual Risk
-
```

Work 검증은 담당 AC와 scope의 판정, actor, 시각, exact `V`와 work item에 기록할 근거를 반환합니다. Verifier는 `Planned -> Implemented`를 직접 기록하지 않습니다. Pass해도 top-level `Reviewed` 전환을 권고하지 않고 해당 work PR의 merge 가능 여부만 반환합니다. Closure에서 모든 AC가 pass이고 blocking finding이 없을 때만 `Reviewed` 전환을 권고합니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Pilot의 Approved/Planned B/C, exact command·runner·manifest·runtime identity와 독립 command review를 확인합니다. Reviewer는 zero-call 계약 비충돌과 account eligibility·retention·공통 예산·cleanup을 검토하고 verifier는 merged terminal receipt의 실제 AC 근거를 확인합니다. Tracked 파일은 main agent만 수정합니다.
