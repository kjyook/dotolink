# ADR 0019: Shared Work validation

Status: Accepted
Date: 2026-09-08

## Context

ADR 0016의 Shared profile은 작은 타입·fixture 변경에도 Frontend 전체 검사를 실행했습니다. Approved `harness-spec-scoped-validation`의 W1은 해당 검사 하한과 한 invocation의 중복 제거를 변경합니다. ADR 0015/0016의 기존 문서와 Reviewed evidence는 수정하지 않습니다.

## Decision

- ADR 0016의 Shared profile 조항만 forward-supersede합니다. 기존 infra/root/workspace/lock/nested manifest predicate와 순서를 유지하며 exact Shared manifest의 export-only 예외만 추가합니다.
- Exact `frontend/packages/shared/src/`의 `map/cartography-assets/`, `map/user-approved-theme-assets/` descendant는 먼저 frontend로 분류합니다. 그 밖의 lowercase `.ts`와 basename을 제외한 exact `fixtures` directory segment의 `.json`은 `shared-v2`입니다. Case folding, BOM 제거, substring 추정과 normalization은 하지 않습니다.
- 나머지 Shared src/non-src와 Design System은 `shared-v1` frontend baseline입니다. 다른 unknown package는 repository aggregate입니다. 새로운 config validator나 dependency graph는 도입하지 않습니다.
- Frozen committed/staged/unstaged/untracked path에 각각 `V -> HEAD`, `HEAD -> index`, `index -> worktree`, `absent -> worktree`를 적용합니다. 추가/수정/삭제는 같은 경로 하한을 가지며 rename-off old/new를 합칩니다. Nonregular/불확정 전이는 repository fallback이고 조회/content/special-file/secret 실패는 실패입니다.
- Exact Shared manifest는 base와 relevant snapshot의 regular UTF-8 JSON object, `@pinpop/shared` 이름, 동일한 non-export key/value를 요구합니다. Exports는 exact `.`/`./subpath`에서 정확한 `types`/`default` string으로 가는 finite mapping이며 target은 canonical `./src/` descendant `.ts` regular file이어야 합니다. Symlink target/ancestor와 unsupported shape는 focused 예외가 아닙니다. Final worktree로 앞선 snapshot 오류를 가리지 않습니다.
- `shared-v2`는 literal Shared tsc, 전체 Shared suite, public export runner와 강제 Web/Native typecheck를 실행합니다. Runner는 physical harness root를 사용하고 모든 bare root/subpath의 types/default resolution을 확인한 뒤 installed Vitest로 실제 import합니다. Direct-source alias는 사용하지 않습니다. Temporary probe는 ignored app `.turbo/`에서 정리합니다.
- Fixed command identity/argv/cwd/env만 한 invocation에서 합치고 강한 force 조건을 유지합니다. Frontend aggregate의 고정 wrapper와 Shared tsc script가 포함 계약과 일치할 때만 Shared baseline을 subsume하며 public export는 항상 별도로 남깁니다. Install은 최대 한 번, application command의 `PINPOP_ROOT_DIR` 제거, fail-fast와 candidate/control identity guard는 유지합니다.
- Direct full은 literal forced `frontend:verify`와 `be:check`를 각 한 번 유지합니다. Quick은 application-none입니다. Split command 순서는 Shared, Web, Native, Backend이고 frontend aggregate 내부 순서는 유지합니다.
- Standalone real runtime probe는 exact committed HEAD의 temporary clone에서 frozen install, Shared positive checks, 성공 cache 생성 뒤 Shared-only 타입 오류의 양쪽 forced consumer failure를 확인합니다. 자동 policy group에 등록하지 않고 policy application-none과 비용을 구분합니다.

## Consequences

작은 Shared Work에서 불필요한 frontend lint/build/runtime test를 줄입니다. 에셋·설정에는 기존 Frontend 검사를 유지합니다. Fixture 위치는 test-only 계약이며 runtime 비사용을 추정하거나 증명하지 않습니다. 단계 간 Pass/receipt/cache 재사용은 도입하지 않습니다.

W1에서 Approved spec의 새 marker/table은 실행 authority가 아닙니다. 기존 no-marker explicit 검사, Closure actual full, Backend bounded selector, mode/exit/lifecycle/secret/scope와 독립 verifier/reviewer 역할은 유지하며 Closure 변경은 W2의 별도 ADR이 소유합니다.
