# ADR 0028: Exact post-merge CI validation reuse

Status: Accepted
Date: 2026-09-29

## Context

Harness Check, Container Smoke와 PostgreSQL Local은 PR에서 성공한 source tree를 squash merge 직후 `develop`에서 다시 검사합니다. PR 번호나 과거 green 상태만으로 두 실행이 같은 입력을 검사했다고 증명할 수 없고, 오래된 run·rerun·synthetic merge와 actual squash tree·workflow/control drift가 섞이면 잘못된 생략이 됩니다. 비용을 줄이더라도 증거가 없거나 애매한 상태는 기존 전체 검사로 닫혀야 합니다.

## Decision

- 각 lane의 first-attempt PR job은 application/test command 전에 canonical `pinpop-ci-validation-receipt-v1` JSON 한 파일을 만들고 seven-day GitHub Actions artifact로 업로드합니다. Receipt는 repository, lane/workflow, run/PR/base/head, 실제 checkout commit/tree/ordered parents, regular workflow blob, versioned control digest, bounded toolchain과 Harness heavy-plan digest를 기록합니다. Receipt 자체는 성공 증거가 아니며 selected run의 terminal `success`만 권위를 부여합니다.
- Harness는 기존 PR-head checkout과 first-parent lifecycle을 유지합니다. Container/PostgreSQL은 기존 GitHub synthetic merge checkout과 ordered parents `[base, head]`를 유지합니다. Actual squash commit tree가 receipt tree와 같고, Container/PostgreSQL synthetic commit을 Git object API로 독립 확인한 경우에만 identity가 일치합니다.
- `develop` push의 GitHub-hosted decision job은 read-only `contents`, `actions`, `pull-requests` 권한만 사용합니다. Non-forced single push, one-parent squash, exact one associated same-repository PR, current-head first-attempt completed-success run, merge 전 24시간 window, exact one non-expired artifact와 모든 receipt/tree/control/plan equality를 확인합니다. Polling, PAT, AWS/product credential과 write permission은 사용하지 않습니다.
- Artifact는 최대 16 KiB의 exactly one regular UTF-8 canonical JSON file이어야 합니다. Extra entry, symlink, traversal, malformed/unknown/missing field, duplicate/ambiguous metadata, API/timeout/pagination/rate-limit/tool/Git 오류는 fixed low-cardinality fallback으로 닫습니다. Artifact 값은 shell command·path·ref 입력으로 실행하지 않습니다.
- Control `pinpop-ci-validation-control-v1`은 모든 lane에서 `.nvmrc`, common receipt/resolver와 lane workflow를 결속합니다. Harness는 private preparation의 transitive authority를 보수적으로 포함하도록 tracked `scripts/harness` tree도 결속합니다. Harness plan `pinpop-ci-harness-plan-v1`은 final mode/breadth/profile/policy/infra/application selector를 canonical digest로 만들며 `ci-bootstrap.sh`의 기존 stdout은 계속 exact `java=true|false` 한 줄입니다.
- Harness decision은 reuse 판정 전에 trusted topology, candidate identity, secret/current-content, lifecycle/document/reference와 canonical plan을 fresh하게 계산합니다. 이 lightweight gate 실패는 workflow 실패를 유지하되 dependent CodeBuild job은 `always()`로 실행합니다.
- 첫 Work는 exact shadow mode입니다. `reuse_exact`과 모든 fallback을 기록하지만 세 CodeBuild heavy job은 decision 성공·실패·skip과 무관하게 항상 실행합니다. 후속 enforce Work는 승인된 natural cohort activation gate를 통과한 뒤에만 literal `reuse_exact`인 자기 lane의 heavy job을 생략하며, schema/resolver/trust boundary는 바꾸지 않습니다.
- Existing event/path applicability, workflow concurrency, CodeBuild lane/size, heavy command/timeout/cleanup과 failure 의미를 유지합니다. Receipt/control path만 Container/PostgreSQL path filter에 더하고 workflow의 predecessor/shadow representation과 helper consumer를 closed selector에 exact 등록합니다.

## Consequences

W1은 compute를 줄이지 않지만 동일성 판정의 정확도와 실제 fallback 분포를 heavy 결과와 나란히 관측할 수 있습니다. Missing evidence나 resolver 오류가 기존 검사를 막지 않으며 W1 merge 자체는 control drift로 full fallback입니다. W2는 lane마다 bounded natural cohort의 최소 pair, exact/fallback 사례, identity 불일치 0건, exact 뒤 heavy failure 0건과 projected active-time 절감 기준을 만족하기 전에는 시작할 수 없습니다. Receipt는 transient artifact라 수동 삭제하지 않고 만료시키며, rollback은 forward change로 decision/receipt wiring을 제거하고 기존 full-only 실행으로 돌아갑니다.
