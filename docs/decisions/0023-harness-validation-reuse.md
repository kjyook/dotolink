# ADR 0023: Local reuse of unchanged policy fixture results

Status: Accepted
Date: 2026-09-10

## Context

Approved `harness-validation-reuse`의 R1-R4는 verifier/reviewer 기록만 추가하거나 같은 구현을 Closure에서 확인할 때 무거운 policy fixture를 반복하는 비용을 줄입니다. 검사 선택 축소와 다른 spec의 corpus 순회는 별도 작업입니다.

## Decision

- ADR0015/0020/0022의 단계 간 재사용 금지와 local final gate의 모든 fixture 실제 재실행 및 단일 runner 호출만 승인 범위에서 forward-supersede합니다. 역할 evidence chain과 current candidate 검증은 유지합니다.
- [SDD](../harness/sdd.md#policy-fixture-reuse)의 초기 9개 synthetic fixture group을 private registry로 관리합니다. Runtime/test/helper/raw fixture·관련 config·도구·환경을 확인하고 원문 Markdown이나 실제 입력 metadata를 투영해 없애지 않습니다. HEAD/branch/evidence commit 번호 자체는 입력으로 추가하지 않습니다. 미등록 group과 확인 불가능한 입력은 실제 실행합니다.
- Realpath Git common directory를 저장소 식별값과 private 저장 위치로 사용합니다. 같은 로컬 저장소 worktree 간 재사용을 허용하고 repository/group/input/result가 일치하는 실제 성공만 읽습니다. 로컬 사용자와 사용자 관리 Git directory를 신뢰하며 동일 OS 사용자의 의도적 위조를 방어하는 서명·원격 provenance는 만들지 않습니다.
- 선택된 group은 각각 별도 process와 runner-owned tempdir에서 실행합니다. 실제 성공 뒤 frozen context/plan/current candidate와 입력을 확인하고 atomic 저장합니다. 실패·중단·drift는 성공 기록을 만들지 않습니다. 누락·손상·사용 불가능한 저장소는 실제 실행으로 복구합니다.
- Work의 로컬 check/scoped와 Closure E preparation이 같은 재사용 결정을 사용합니다. Preparation은 여전히 plan이며 Pass를 발급하지 않습니다. 현재 diff·secret·topology·lifecycle·artifact·참조·parity 검사는 새로 수행합니다. Closure final은 E의 병합 계보와 완료 기록을 확인하며 historical fixture/통합검사를 재선택하지 않습니다.
- CI는 로컬 cache를 읽거나 저장하지 않습니다. Direct quick/full/test-policy, 명시적 승인 harness/repository, legacy no-marker 및 별도 actual full/manual/integration 의무는 실제 실행합니다. Application 검사, install, Backend timing과 standalone runtime probe는 재사용 범위 밖입니다.
- 실행과 재사용, 원래 command/Pass/완료 시간/소요 시간을 구분합니다. Private JSON은 public evidence schema가 아니며 재사용된 결과를 방금 실행한 것처럼 기록하지 않습니다.

## Consequences

자동 full 선택에서 동일 입력 결과가 모두 있으면 12개 중 9개 group의 반복 실행을 줄일 수 있습니다. 남은 3개 group과 현재 candidate 검증 시간은 계속 필요하며 고정 시간 단축률은 보장하지 않습니다. 입력 누락이 주요 위험이므로 공통 runtime 및 helper 입력은 보수적으로 포함하고 별도 회귀에서 invalidation·worktree 공유·부분 hit 격리·실패·CI/explicit 경계를 확인합니다. 문제 발생 시 private 결과를 제거하고 direct full로 실제 검증할 수 있습니다. 기존 accepted ADR과 completed artifact는 소급 수정하지 않습니다.
