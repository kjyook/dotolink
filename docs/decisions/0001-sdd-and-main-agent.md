# ADR 0001: SDD Lifecycle And Main-Agent Implementation

## Status

Accepted

## Date

2026-07-11

Last updated: 2026-09-07

## Context

PinPop은 기능 요구사항과 구현 사이의 drift를 줄이면서, subagent의 컨텍스트 분리 장점은 planning과 검증에 활용해야 합니다.

Main agent가 활성 spec의 충분성을 판단해 Planner 호출 여부까지 선택하면 도구나 작업자에 따라 구현 계획의 품질과 승인 흐름이 달라질 수 있습니다. Codex와 Claude가 같은 lifecycle을 따르려면 Planner 호출 조건, 계획 기록 책임, 재개와 재계획의 경계를 공통 계약으로 고정해야 합니다.

문서상 class 하한과 재승인 초기화만 선언하고 validator가 강제하지 않으면 낮은 class 또는 stale metadata로 reviewer와 approval gate를 우회할 수 있습니다. 또한 `Execution approval: Pending`인 Reviewed high-risk spec은 merge 후 immutable이므로, spec을 다시 수정하지 않고 후속 실행을 승인하고 결과를 남길 별도 artifact가 필요합니다. 두 도구의 역할 이름만 비교해서는 workflow skill과 safety metadata drift를 검출할 수 없습니다.

## Decision

- `feature`, `contract`, `high-risk`는 승인된 spec을 기준으로 구현합니다.
- 모든 spec-gated 변경은 `spec PR -> one or more work PRs -> closure PR` topology를 사용하며 work와 closure를 한 PR에 합치지 않습니다.
- 최초 harness bootstrap PR은 `main`에 merge하고 그 정확한 merge SHA에서 `develop`을 생성합니다. 이후 spec, work, closure와 execution-record PR은 `develop`을 base로 사용하며 `main` 승격은 별도 release flow에서 관리합니다.
- CI는 bootstrap PR의 `main` base와 이후 PR의 `develop` base를 event metadata로 강제합니다. 최초 `develop` 생성 push는 HEAD가 그 시점의 trusted `origin/main` tip과 정확히 같은 경우에만 허용하므로 bootstrap merge 직후 branch를 생성합니다.
- Spec PR은 Approved spec과 `Planned` work item을 source보다 먼저 `develop`에 merge합니다.
- Work item은 stable ID, surface, canonical path scope, AC mapping, dependency, merge-safety와 verification plan을 승인 계약으로 고정하고 `Planned -> Implemented -> Merged` lifecycle을 사용합니다.
- Material reapproval 뒤 prior completed first-parent lineage가 있는 item은 source 변경 없는 evidence-only revalidation work PR을 허용하며, 그렇지 않은 work PR은 declared source 변경을 포함합니다.
- Work verifier/reviewer evidence는 각 최초 `Pass` 전환 commit에 고정하고 이후 변경 시 해당 검증 또는 review를 다시 요구합니다.
- Work PR은 exact Approved `develop` first-parent snapshot과 정확히 한 work item에 바인딩하고 spec/review를 수정하지 않습니다.
- Closure PR은 모든 work가 `develop`에 merge된 뒤 lifecycle artifact만 변경하며 각 work merge ref와 aggregate Implementation ref를 trusted `develop` first-parent full SHA로 기록합니다.
- Surface별 class 하한은 `backend/web/native/repository -> feature`, `shared -> contract`, `infra -> high-risk`이며 복수 surface에는 가장 높은 하한을 적용합니다.
- Lifecycle은 `Draft -> Ready -> Approved -> Implemented -> Reviewed`를 사용합니다.
- 모든 새 `feature`, `contract`, `high-risk` planning flow는 활성 spec의 존재나 완성도와 관계없이 Planner를 호출합니다.
- Planner는 활성 spec, 관련 ADR, current-state, surface rule과 현재 코드를 확인해 현재 revision의 `Implementation Plan`을 생성하고, main agent만 이를 spec에 기록합니다.
- Planner가 생성한 계획이 그대로 유지되는 기존 `Ready` 또는 `Approved` 작업의 단순 재개는 새 planning flow로 보지 않으며 Planner를 다시 호출하지 않습니다.
- `Ready`에서 main agent는 구현 계획을 사용자에게 제시하고 명시적 승인 전까지 구현을 시작하지 않습니다.
- `Approved` 전환에는 `Approval: Approved`, `Approved by`, `Approved at`, `Approval reference`가 필요합니다.
- `Approved`는 구현이 승인됐지만 완료 근거를 기록하기 전인 상태이므로 approval metadata를 제외한 implementation ref, review와 verification evidence를 canonical placeholder로 유지합니다.
- Approval metadata는 scope, contract와 현재 구현 계획 전체에 대한 승인을 의미합니다.
- Material plan change가 생기면 구현을 중단하고 Planner가 계획을 다시 생성합니다. Main agent는 새 계획을 기록한 뒤 `Ready`와 `Approval: Pending`으로 되돌리고 기존 승인 metadata를 초기화해 재승인받습니다.
- `Draft`와 `Ready`는 승인, implementation ref, review와 verification metadata가 canonical placeholder 상태여야 하며 high-risk execution approval도 초기화합니다.
- High-risk spec은 모든 lifecycle status에서 `Execution approval: Pending`, execution 승인자, 승인 시각과 command를 `N/A`로 유지합니다. Main agent는 Reviewed merge 후 execution record에서 proposed exact command를 사용자에게 제시하고 approval metadata와 함께 기록합니다.
- Spec/work/closure PR에서는 high-risk 외부 command를 실행하지 않습니다. Reviewed merge 후 모든 외부 실행은 별도 execution record에서 command review와 human approval을 받습니다.
- 실제 구현과 수정은 main agent가 수행합니다.
- Subagent는 Planner, Verifier, Reviewer 역할만 수행합니다.
- 모든 spec 기반 변경은 Verifier를 거칩니다.
- Contract와 high-risk의 work 및 closure는 독립 Reviewer를 거치며 work 결과는 item에, aggregate 결과와 `review.md`는 closure에만 기록합니다.
- Codex와 Claude adapter는 같은 tool-neutral lifecycle과 역할 계약을 참조하며 이를 도구별 설정에서 재정의하지 않습니다.
- Codex는 `.codex/agents/`와 `.agents/skills/`, Claude는 `.claude/agents/`와 `.claude/skills/`에서 같은 세 역할과 다섯 workflow 계약을 제공합니다.
- Merge 후 high-risk 실행은 `docs/executions/<feature-slug>/<execution-id>.md`의 `Prepared -> Approved -> Executed | Failed | Cancelled` lifecycle로 관리합니다.
- Approved execution record가 `develop`에 merge된 뒤에만 exact command를 실행하며 terminal 전환에서 승인된 target, scope, command, rollback, verification과 approval metadata를 변경하지 않습니다.
- 같은 승인 범위·Preconditions 아래 exact command를 같은 execution ID로 순차 재시도할 수 있으며 개별 실패로 승인을 소진하거나 즉시 terminal Failed로 전환하지 않습니다. 최종 결과 PR 하나를 작성하기 전까지 Approved record와 result placeholder는 byte-identical하게 유지합니다. 시도별 승인·PR·새 ID·전역 횟수 상한은 추가하지 않습니다.
- 같은 목적·대상·권한·영향 범위의 환경 준비·복구는 필요한 명령으로 수행하고 사전 열거·별도 재승인을 요구하지 않습니다. 매 실제 주 명령 시도 전에 merged gate·승인 내용·Preconditions 및 기존 Git 이력·lockfile 등을 통한 검토·승인된 실행 코드·관련 의존성의 동일성을 확인합니다. 기존 누적 예산·기한과 명시적 one-shot·재시도 제한은 유지하며 진행 중 작업·불명확한 부분 효과는 확인·정리합니다.
- Terminal metadata는 전체 시도의 첫 주 명령 시작, 최종 결과 확정, 마지막 실제 주 명령 실행자·종료 코드와 검증·정리를 포함한 Result를 기록합니다. Failed에서만 복구 불가능한 종료 코드를 정확한 Unknown으로 기록하고 사유·확인된 영향·남은 불확실성과 필요한 후속 조치를 기존 evidence에 남깁니다. Executed/Pass/0, 주 명령 미호출 Cancelled/Not run/N/A와 승인·actor·timestamp·terminal 불변성은 유지합니다.
- 실행 직전 gate는 injectable PR base가 아니라 trusted `origin/develop`에 HEAD와 clean worktree/index를 고정하고, execution artifact의 regular `100644` type/mode와 timestamp 순서를 검증합니다.
- Canonical execution-record-only PR은 별도 `execution` phase로 검증하며 mixed diff는 execution-only로 취급하지 않습니다.
- PR base에 canonical harness 계약과 pre-PR entrypoint가 모두 없는 최초 bootstrap은 선행 integration ref가 필요한 `spec -> work+ -> closure` phase topology gate만 생략합니다. 둘 중 하나라도 base에 있으면 이 경로는 닫히며 정적 lifecycle, parity, secret, core lifecycle 검사와 변경 surface 검증은 bootstrap에서도 모두 실행합니다.
- Validator는 role/skill exact set, canonical adapter metadata, safety invariant, 대응 skill 본문과 entrypoint parity를 검사합니다.
- Validator는 `Implementation Plan` 구조와 lifecycle invariant를 검사합니다. 실제 Planner 호출 provenance는 대화 기록, Planner 산출물과 spec 변경 이력으로 감사합니다.
- 필수 `scripts/harness/test-policy.sh`는 lifecycle과 구현 순서를 대표하는 compact core suite를 실행합니다. `full` 인자를 주면 bootstrap, spec lifecycle, multi-PR lifecycle, surface classification, agent parity, execution lifecycle, secret scanning의 extended suite를 선택할 수 있습니다.
- Feature spec tree는 단일 slug 아래의 canonical `spec.md`, `work-items/<work-id>.md`와 조건부 `review.md`만 허용하며 nested artifact, orphan work/review와 비정규 ID를 fail-closed로 거부합니다.
- Pre-PR gate는 spec/work/execution validator, diff 기반 PR phase·scope gate, branch topology, parity, secret, compact core suite와 관련 application 검증을 수행합니다.
- Extended suite는 하네스 validator나 fixture를 깊게 변경할 때 담당자가 명시적으로 실행하는 유지보수 도구입니다. `main`은 release safety branch로 유지합니다.

## Consequences

- 구현 소유권과 책임이 main thread에 유지됩니다.
- 승인되지 않은 계약을 구현하는 위험이 줄어듭니다.
- 사용자가 구현 전에 접근 방식, 영향 범위와 검증 계획을 확인할 수 있습니다.
- 활성 spec이 충분한 경우에도 Planner가 현재 revision의 계획을 생성하므로 Codex와 Claude의 planning 품질과 승인 진입점이 일관됩니다.
- 변경 없는 `Ready` 또는 `Approved` 작업에는 Planner를 중복 호출하지 않아 필수 planning 비용을 제한합니다.
- Material plan change는 Planner 재계획과 사용자 재승인을 요구하므로 기존 승인이 변경된 구현에 암묵적으로 승계되지 않습니다.
- Surface 하한과 reset 상태가 자동 검증돼 낮은 class 및 stale approval 우회가 차단됩니다.
- Reviewed spec의 불변성을 유지하면서도 merge 후 high-risk 실행의 승인 snapshot과 결과를 Git history로 감사할 수 있습니다.
- Execution approval과 최종 result는 별도 PR로 남기며 환경·로그인 오류나 개별 실패 때마다 PR을 반복하지 않습니다. 기존 validator는 승인 snapshot과 terminal artifact를 검사하고 실제 외부 작업의 반복 안전성·비용 판단은 기존 main agent/verifier/reviewer가 담당합니다.
- 최초 bootstrap 예외는 base의 canonical harness 부재로만 판정되므로 `main`에 harness가 들어간 뒤에는 재사용할 수 없습니다. 이후 lifecycle은 bootstrap merge SHA에서 분기한 `develop`에서 시작합니다.
- Codex와 Claude의 workflow adapter 추가·삭제·본문 변경과 핵심 safety 설정 drift가 CI에서 드러납니다.
- 모든 PR은 실제 lifecycle, 구현 순서, parity, secret과 surface 검증을 유지하면서 긴 policy fixture suite를 기본 gate에서 제외해 피드백 시간이 줄어듭니다.
- 승인, 구현 slice와 aggregate 종료가 서로 다른 Git snapshot으로 남아 하나의 spec을 여러 merge-safe PR이 구현할 수 있습니다.
- Work PR은 top-level spec을 조기 종료하지 않으며 closure가 실제 mainline merge commit과 전체 검증을 근거로 최종 Reviewed artifact를 만듭니다.
- Spec-gated 변경은 최소 세 PR이 필요해 작은 feature의 lead time은 늘어나지만, work item을 충분히 큰 merge-safe 단위로 계획해 불필요한 분할을 제한합니다.
- 하네스 유지보수자는 extended suite 또는 도메인별 test group을 선택해 실패 범위를 좁혀 재현할 수 있습니다.
- 일반 feature도 명확한 verifier 종료 단계를 갖습니다.
- Spec metadata와 검증 스크립트를 지속적으로 관리해야 합니다.
- 정적 validator만으로 실제 Planner 호출을 증명할 수 없으므로 호출 provenance는 대화 기록, Planner 산출물과 spec 변경 이력 관리에 의존합니다.
