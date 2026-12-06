# ADR 0015: Harness v2 Current-Diff Validation

## Status

Accepted

## Date

2026-08-30

## Context

기존 harness는 승인 시점의 key projection, 이후 branch 영향과 scope 보완 기록을 조합해 repository history를 반복 재해석했습니다. Harness test, shared control file 또는 무관한 `develop` 전진도 이미 구현된 work evidence와 closure를 stale, reset 또는 reapproval 대상으로 만들 수 있었고, 여러 producer와 renderer가 같은 결정을 중복 표현했습니다.

현재 PR의 실제 변경, 승인된 mutation scope와 현재 candidate를 직접 검사하면 lifecycle 안전 경계는 유지하면서 unrelated history 전파를 제거할 수 있습니다. 기존 terminal evidence와 아직 열린 pre-v2 artifact의 legacy metadata는 역사이므로 소급 rewrite하지 않아야 합니다.

## Decision

- Validation authority는 `current-diff-v2`입니다. Trusted endpoint `D`가 commit으로 resolve된 뒤 comparison base `V=git merge-base(D,HEAD)`를 계산합니다.
- Dispatcher는 `V..HEAD` committed, staged, unstaged와 nonignored untracked path를 rename-off NUL dataset으로 한 번 freeze하고 sorted-unique union을 만듭니다. Routing, lifecycle, scope와 changed-content consumer는 이 frozen dataset만 사용합니다. Secret scan의 changed-commit blob 검사는 유일한 history 예외입니다.
- Public interface는 positional argument가 없는 `harness:quick`, `harness:scoped`, `harness:full`, `harness:check`입니다. 모든 canonical invocation은 common branch topology를 한 번 실행하고 exact `mode=quick|scoped|full` 한 줄을 출력합니다. Exit은 `0=Pass`, `1=validation/test/tool/ref/environment failure`, `2=invalid CLI invocation`입니다.
- Quick은 changed shell/JSON/whitespace, focused parity/policy와 secret 검사만 수행합니다. Scoped는 quick에 current lifecycle phase, Approved work `Path scope`와 affected application profile을 더합니다. Full은 strict superset으로 active/nonterminal corpus, terminal immutability, agent parity, reduced policy suite와 frontend/backend aggregate를 수행합니다. Check는 frozen diff를 분류하며 control, infra와 unknown은 full로 승격합니다.
- `Path scope`는 canonical exact path 또는 trailing-slash directory root의 mutation authority입니다. Directory root 아래 새 file은 포함되며 범위 밖 mutation이나 static contract 변경은 material reapproval이 필요합니다.
- Current work의 verifier evidence는 exact `V`와 current candidate에 결속합니다. Evidence 뒤 source 변경은 미병합 verifier/reviewer commit을 버리고 최신 source 위에서 단일 evidence chain을 다시 구성합니다. Trusted endpoint 전진만으로 prior evidence를 reset하지 않고 rebase로 `V`가 바뀐 current work만 재검증합니다.
- Unchanged base-`Reviewed` feature tree와 terminal execution record는 opaque immutable history로 semantic corpus 재파싱에서 제외합니다. Current diff mutation은 계속 fail-closed합니다.
- Exact comparison base에 이미 존재하는 legacy freshness line과 compatibility section은 ordered bytes가 동일할 때만 inert metadata로 운반합니다. 이를 scope, profile 또는 evidence authority로 사용하지 않고 새 artifact에 추가하거나 수정·삭제·재정렬할 수 없습니다.
- Existing spec/work/closure topology, dependency와 first-parent lineage, `Superseded`, closure-only AC, verifier/reviewer, secret scan, agent parity와 post-merge high-risk execution 경계는 유지합니다.
- 이 결정은 ADR 0004, ADR 0008, ADR 0009의 active authority 전체와 ADR 0003의 Scope Amendment authorization, append-only grant와 amendment-driven revalidation 조항만 supersede합니다. 해당 ADR과 historical artifact 본문은 삭제하지 않습니다.

## Consequences

- Harness/control 변경은 그 PR에서 full 검증하지만 unrelated work evidence나 terminal closure를 다시 열지 않습니다.
- Application PR은 안전하게 분류된 affected profile만 실행하고 영향이 불명확하면 full로 실패 없이 축소하지 않습니다.
- Runtime policy/control은 과거 projection, renderer와 amendment consumer를 제거해 작아지며 base-existing compatibility parser는 active legacy record가 사라질 때까지 한시적으로 남습니다.
- Evidence 뒤 source를 고치려면 새 reset 상태를 추가하는 대신 미병합 evidence commit을 재구성해야 합니다.
- v1 executable 일부 복원이나 전체 work의 raw revert는 유효한 rollback이 아닙니다. Merge 뒤 변경은 승인된 successor rollback work 또는 forward fix로 수행합니다.
