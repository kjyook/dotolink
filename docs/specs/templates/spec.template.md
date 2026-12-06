# Spec: {{FEATURE_TITLE}}

Status: Draft
Change class: {{CHANGE_CLASS}}

Approval: Pending
Approved by: TODO
Approved at: TODO
Approval reference: TODO

Owner: TODO
Related issue: TODO
Created at: {{CREATED_AT}}
Feature slug: `{{FEATURE_SLUG}}`
Surfaces: {{SURFACES}}
Affected domains: {{AFFECTED_DOMAINS}}
Implementation ref: TODO

Execution approval: {{EXECUTION_APPROVAL}}
Execution approved by: {{EXECUTION_APPROVED_BY}}
Execution approved at: {{EXECUTION_APPROVED_AT}}
Execution scope: {{EXECUTION_SCOPE}}
Execution command: {{EXECUTION_COMMAND}}

Review required: {{REVIEW_REQUIRED}}
Review result: Pending
Reviewed by: TODO
Reviewed at: TODO

## Intent

{{FEATURE_SUMMARY}}

## Scope

- TODO

## Non-goals

- TODO

## Requirements

- R1. TODO

## API / Data / UI Contract

- Backend API: TODO
- Persistence / migration: TODO
- Shared types: TODO
- Web UI: TODO
- Native UI: TODO
- Security / privacy: TODO
- Observability: TODO

## Domain Impact

Domain references:
- `docs/rules/domains/README.md`
- `docs/rules/domains/{{DOMAIN_SLUG}}.md`

Handoff impact:
- {{SOURCE_DOMAIN}} -> {{TARGET_DOMAIN}}: TODO

Deviations:
- None

No affected domain reason: N/A

CBT impact: Not applicable: TODO

## Implementation Plan

- Expected modules/files: TODO
- Sequence: TODO
- Contract impact: TODO
- Verification approach: TODO
- Risks and rollback: TODO

## Work Items

- `TODO`

## Acceptance Criteria

- [ ] AC1: TODO

## Verification Plan

Validation contract: spec-impact-v1

| Phase | Work ID | Targets |
| --- | --- | --- |
| work | work-id | TODO |
| closure | N/A | TODO |

- Ready 전에 `work-id` row를 모든 live Work ID로 교체합니다. Targets는 sorted-unique comma-space CSV의 `backend, frontend, harness, native, repository, shared, web` 또는 단독 `none`입니다. 승인 targets는 실제 변경 하한에 추가되며 Superseded row는 넣지 않습니다. Draft의 TODO는 실행 권위가 없습니다.
- Automated: Work의 `pnpm run harness:check` 및 필요한 추가 검사. Closure의 승인 검사·integration은 고정 E에서 수행하고 final `harness:check`는 완료 문서 gate로 기록
- Manual / feature integration beyond the selected app/package baseline: TODO

## Verification Results

Result: Pending
Base ref: TODO

- Command: TODO
  - Result: Pending

## Verification Review

Verdict: Pending

- AC1: Pending

## Open Decisions

Blocking decisions: Yes

- [ ] TODO
