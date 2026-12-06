# ADR 0009: Material Reapproval Amendment Compaction

## Status

Superseded by ADR 0015

## Date

2026-08-13

## Context

ADR 0003은 승인 뒤 발견한 exact-path 누락을 `Implemented` 또는 `Merged` work item의 append-only `## Scope Amendments`로 보존합니다. 동시에 material reapproval은 prior-completed item을 amendment section이 허용되지 않는 canonical `Planned`로 reset합니다. 이 두 규칙 사이에는 과거 amendment가 있는 completed item을 정식 재승인과 재검증으로 옮기는 경로가 없었습니다.

과거 grant를 조용히 삭제하거나 일부만 새 scope로 옮기면 human authorization 경계가 약해집니다. 반대로 과거 grant를 새 승인에 전부 흡수했는데도 영구히 reset을 금지하면 최신 harness 계약에 따른 evidence-only revalidation이 불가능합니다.

## Decision

- 하나의 Approved Planned snapshot부터 다음 material reapproval까지를 amendment approval epoch로 봅니다.
- Artifact-only material reapproval에서 base item이 `Implemented`이고 prior completed first-parent lineage가 있을 때만 amendment compaction 후보가 됩니다.
- 새 spec은 base보다 늦은 `Approved at`과 다른 `Approval reference`를 사용해야 하며 새 approval은 변경된 static scope 전체를 승인합니다.
- 새 work item은 verification/review evidence와 `## Scope Amendments`가 없는 canonical `Planned`여야 합니다.
- Base amendment의 모든 exact `Path`는 새 `Path scope`의 exact path 또는 canonical trailing-slash directory prefix로 포함돼야 합니다. 하나라도 빠지면 item과 path를 밝히고 fail-closed합니다.
- Full absorption이 확인되면 과거 grant는 Git first-parent history에 남기고 새 Approved Planned snapshot에서 새로운 approval epoch를 시작합니다.
- 같은 epoch에서는 기존 grant의 수정, 삭제, 재정렬을 계속 금지하고 새 누락만 기존 문법과 authorization 규칙으로 끝에 append합니다.
- 이 결정은 material-reapproval epoch 경계에서만 ADR 0003의 영구 append-only 해석을 부분 대체합니다. Superseded, branch-impact, digest, execution과 일반 work/closure 계약은 바꾸지 않습니다.

## Consequences

- 과거 amendment가 있는 completed item도 새 human approval과 전체 scope 흡수를 거쳐 canonical Planned revalidation 경로로 돌아갈 수 있습니다.
- Validator는 새 승인의 freshness, base status와 completed lineage, Planned shape와 모든 prior amendment path coverage를 함께 검사합니다.
- 일부 흡수, stale approval, non-reapproval 삭제와 same-epoch tamper는 계속 차단됩니다.
- Compaction 이후의 revalidation evidence는 새 epoch에서 다시 생성해야 하며 과거 verifier/reviewer evidence를 carry-forward하지 않습니다.
