# ADR 0031: 분리된 앱 CI의 exact 검증 재사용

Status: Accepted
Date: 2026-10-09

## Context

[ADR 0030](0030-ci-validation-lane-separation.md)은 Harness policy와 제품 앱 실행을 분리하고 monolithic Harness receipt를 퇴역시켰습니다. 재승인된 reuse spec은 그 구조 위에서 Shared·Web·Native·Backend에만 PR→develop 중복 실행 생략을 연결합니다. 이전 W1/repair 완료 근거와 실패 cohort는 역사적 기록이며 새 성공 표본이 아닙니다.

## Decision

- PR에서는 선택된 앱을 실제 실행합니다. Fresh preparation·기존 여섯 hint 대조 뒤 install/app 명령 전에 새 `pinpop-ci-application-receipt-v1`을 준비하고 별도 optional step으로 seven-day artifact를 업로드합니다. 생성/upload 실패는 로그에 남기고 앱 실행을 유지합니다. Preparation·identity·app 실패를 optional 처리하지 않습니다. Receipt는 명령이나 Pass 선언이 아닙니다.
- `develop` push의 성공한 plan 뒤 Ubuntu·10분 `reuse` job이 read-only contents/actions/pull-requests 권한으로 각 lane을 독립 판정합니다. Ordinary first-attempt single squash, 유일한 same-repository merged PR/current head, merge 전 24시간 안의 attempt-1 terminal-success workflow와 해당 app job, 유일한 bounded artifact·digest·strict ZIP/schema를 요구합니다. Missing·ambiguity·expiry·API/parse/timeout·unknown 상태는 closed fallback입니다. 조회마다 최대 100건의 complete page만 받고 임의 URL·명령·path를 artifact에서 실행하지 않습니다.
- 실제 PR-head commit/tree/ordered parents를 독립 대조하며 PR-head **전체 tree**가 실제 squash tree와 같아야 합니다. Historical receipt base는 실제 commit이고 push before의 ancestor여야 하지만 현재 PR API base와 같을 필요는 없습니다. Canonical workflow ref/SHA의 실행 결속과 그 SHA에서 읽은 regular workflow blob을 trusted push blob과 비교합니다. Synthetic workflow의 전체 tree를 tested head tree로 오인하지 않습니다.
- `before..after`의 workflow·`.nvmrc`·tracked harness tree control 변화는 fallback입니다. Cross-run 비교는 기존 runner의 lane별 actual branch/coverage/force/install/Backend selector typed projection digest만 사용합니다. 전체 policy/lifecycle digest는 cross-run 앱 동등성 조건이 아니며 기존 same-run 여섯 hint 대조는 유지합니다. Receipt에 실행 명령을 담거나 별도 command registry를 만들지 않습니다.
- Selected app은 성공한 reuse job의 자기 literal `reuse_exact`일 때만 job 전체를 skip합니다. Handled fallback과 예상치 못한 decision failure/missing output은 기존 앱 실행으로 돌아갑니다. Plan 실패·전체 취소에는 실행을 강제하지 않습니다. Final `harness`는 plan/policy success, unselected skip, selected fallback success, proven exact skip, selected Infra success를 구분하며 decision failure/malformed output·취소·unproven skip을 실패로 닫습니다. Policy와 선택된 Infra는 재사용하지 않습니다.
- Plan·worker의 preparation, 실제 앱 명령, checkout/event context, first-attempt PR 취소, CodeBuild slot/queue·setup/cache, public/local 명령과 Closure E 검증은 그대로입니다. New workflow bytes는 split predecessor→reuse 및 reuse→same reuse의 regular 100644 frozen pair만 exact 등록하며 unknown/unrelated/mode 변화는 거부합니다. Helper와 fixture consumer 등록을 같은 Work에 포함합니다.

ADR 0030의 selected-success-only 집계와 Harness receipt 퇴역 경계에 새 app-only proof 예외를 전향 추가합니다. ADR 0028의 옛 Harness activation cohort(10건/14일/minimum pair/25%)는 이번 재승인된 앱 활성화 의무로 대체합니다. 두 accepted ADR 자체와 기존 completed Work evidence는 수정하지 않습니다. Container/PostgreSQL v1 schema/resolver·shadow/workflow는 유지하고 공용 HTTP·strict ZIP decoder만 좁게 재사용합니다. 로컬 policy cache와 외부 GitHub/AWS 설정은 변경하지 않습니다.

## Consequences

Exact app은 CodeBuild job·checkout/install/check 전체가 생략됩니다. 하지만 policy/Infra·decision 비용은 남으며 job wall/queue와 active compute를 구분해야 합니다. Work PR에서는 네 app producer/receipt와 applicable Container/PostgreSQL CI의 실제 성공을 확인하고, own merge의 control-change fallback 및 후속 자연 exact 최소 한 lane과 fallback 실제 성공은 Closure에서 확인합니다. 구현·fixture 성공은 실제 생략이나 절감 관측 완료가 아닙니다. 미관측 lane과 실제/추정 절감을 구분합니다.

병합 전에는 candidate를 수정·폐기할 수 있습니다. 병합 뒤 rollback은 별도 승인된 forward correction으로 네 앱을 `needs: plan`의 selected full-execution 조건으로 되돌리고 final을 selected success/unselected skip으로 복구합니다. Reuse 의존/receipt wiring·selector exact mapping·tests·현행 문서를 함께 정렬해야 하며 final만 먼저 selected skip을 허용하거나 workflow hash만 먼저 등록하지 않습니다. 기존 실패/receipt 기록과 completed evidence는 보존하고 설정 변경·수동 rerun·인위적 event로 근거를 만들지 않습니다.
