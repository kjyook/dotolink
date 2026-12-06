# Work Item: {{WORK_TITLE}}

Status: Planned
Feature slug: `{{FEATURE_SLUG}}`
Work ID: `{{WORK_ID}}`
Approved spec ref: TODO
Surfaces: {{SURFACES}}
Path scope: {{PATH_SCOPE}}
Acceptance criteria: {{AC_IDS}}
Depends on: N/A
Owner: TODO
Merged ref: TODO
Verification base ref: TODO
Verification result: Pending
Verified by: TODO
Verified at: TODO
Review result: Pending
Reviewed by: TODO
Reviewed at: TODO

## Scope

- TODO

## Merge Safety

- TODO

## Verification Plan

- Parent spec의 `spec-impact-v1` work row와 actual current-diff 하한을 함께 검증합니다. Exact-base no-marker Approved의 explicit 계획은 material reapproval 전까지 유지합니다. 별도 integration/manual AC와 실제 command/exit/count/local 또는 CI duration을 기록합니다.
- `pnpm run harness:check`로 current candidate를 검사합니다. Evidence 뒤 source가 바뀌면 미병합 evidence commit을 버리고 최신 source 위에서 verifier/reviewer chain을 다시 구성합니다.

## Verification Results

Result: Pending

- Command: TODO
  - Result: Pending

## Review Results

Result: Pending

- Finding: Pending
