# ADR 0022: Impact-based harness policy fixture selection

Status: Accepted
Date: 2026-09-09

## Context

Approved `harness-policy-fixture-selection`은 full validation depth에 결합된 전체 fixture 실행과 public-interface routing 검사의 중첩 실제 회귀를 줄입니다. 기존 full invocation에서 Backend selection은 세 번, classifier와 dispatcher는 두 번 실행됐습니다. Corpus 범위, application 선택, install과 CI 결과 재사용은 이 결정의 범위 밖입니다.

## Decision

- ADR0015/0016/0020의 automatic full depth와 전체 policy fixture 실행 결합만 forward-supersede합니다. Public mode/exit, common safety, full corpus/parity, application breadth/profile/force, lifecycle/approval와 fresh final gate는 보존합니다.
- Private `select-policy-checks.mjs`가 승인 spec R5-R9의 finite exact path→group mapping을 소유합니다. 공통 실행 경계는 full, 개별 test file은 자기 group, control은 지정 consumer union, 알려진 문서/application은 none입니다. Unknown은 full, malformed NUL/UTF-8·empty/duplicate/unsorted record·authority/plan drift는 failure입니다. Case folding, BOM 제거, path normalization이나 generic dependency 분석을 하지 않습니다. 새 control/dependency는 같은 승인 변경에서 mapping과 회귀를 정렬합니다.
- Group ID와 순서는 classifier, backend-selection, shared-selection, spec-selection, current-content, legacy-compatibility, secret-scanning, lifecycle-v2, artifact-validation, execution-v2, public-interface, dispatcher로 유지합니다. Runner는 한 invocation에서 한 번 호출하고 선택 body는 각각 한 번 실행합니다. No-argument core와 explicit full/groups는 유지하며 중복 explicit group을 제거합니다.
- 입력은 frozen current union과 marker Closure E 준비의 이미 검증된 live Work merge union뿐입니다. 삭제/rename old/new와 뒤 Work의 복원도 union에서 보존합니다. 추가 history enumeration, 넓은 Path scope, Superseded나 unrelated feature/develop history는 선택 권위가 아닙니다.
- Explicit `harness:full`, 최종 repository aggregate/fallback, executable 승인 table의 harness/repository, legacy no-marker Approved full-depth Work와 Closure E 준비는 full입니다. 승인 declaration provenance를 automatic Closure targets와 합치기 전에 보존해 inferred harness/full depth만으로 전체 fixture를 강제하지 않습니다. Spec-only table/prose는 실행 권위가 아니며 별도 explicit full policy와 manual/integration AC는 유지합니다. 신규 planning은 자동 하한을 반복하려고 harness를 선언하지 않습니다.
- Direct quick은 exact package.json 또는 scripts/harness/, docs/harness/, docs/specs/templates/ descendant trigger가 있을 때만 같은 current union에 mapping을 적용합니다. Trigger 없는 AGENTS/domain/unknown-only는 none, trigger+unknown은 full입니다. Quick은 declaration/legacy/repository override를 사용하지 않으며 application-none입니다.
- Work dispatcher와 Closure E preparation은 같은 selector와 literal argv를 사용합니다. None은 policy command 0개이며 new plan/argv와 current/merged inputs는 기존 hash/identity guard에 결속됩니다. Source-free boundary, scope cleanup, 검증 기준 및 command 전후 identity를 유지하고 preparation은 Pass를 발급하지 않습니다.
- Public-interface routing은 실제 runner/selector를 복사한 temporary fixture의 group body만 count/order/failure sentinel로 대체합니다. Production skip flag나 assertion 삭제 없이 real full suite의 각 group을 top-level에서 한 번 실행합니다. Standalone real runtime probe와 단계별 fresh gate는 유지합니다.

## Consequences

문서·adapter·개별 control 변경의 자동 fixture 비용이 줄고 full suite의 중첩 실행이 없어집니다. 선택 결과와 sentinel count는 실제 회귀 성공 또는 고정 시간 단축의 증거가 아닙니다. Self-hosting selector/runner/dispatcher/SDD Work와 그 Closure E 준비는 full fixture를 실제 실행하고 command/exit/duration 및 각 real group count를 기록합니다. 누락된 dependency는 주요 위험이므로 closed mapping, unknown full fallback과 독립 검토를 유지합니다. Closure final은 [SDD](../harness/sdd.md#closure)에 따라 historical fixture를 선택하지 않습니다. Completed evidence나 기존 승인 target은 소급 변경하지 않습니다.
