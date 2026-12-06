# ADR 0020: Spec-scoped Work and Closure validation

Status: Accepted
Date: 2026-09-09

## Context

Approved `harness-spec-scoped-validation`은 앱·패키지 단위 영향 범위와 한 실행 안의 중복 제거를 선택했습니다. W1의 Shared 최적화 뒤에도 Closure 전체 application 의무와 역할별 blanket suite 요구가 남아 있어, 선언·lineage·selection·workflow를 같은 W2에서 정렬합니다.

## Decision

- `spec.md`의 기존 Verification Plan에 exact `Validation contract: spec-impact-v1`과 closed target table을 둡니다. Shared parser가 schema, lifecycle과 selection에서 exact marker/table, live Work coverage, Superseded 제외, sorted-unique CSV와 immutable approval을 확인합니다. 새 top-level metadata, Work evidence field, free command/selector는 없습니다.
- 선언은 current Work 또는 Closure의 actual 하한에 추가하는 권위입니다. `none`으로 하한을 줄일 수 없고 spec/reapproval 표 자체는 앱을 실행하지 않습니다. `harness`는 full policy depth이며 application aggregate를 뜻하지 않습니다.
- Closure는 고정 E의 Approved contract, 모든 live Work의 trusted first-parent M, exact Implemented blob, Planned parent/Approved static bytes와 dependency 순서 확인 후 각 `M^1..M` actual paths를 invocation당 한 번 NUL로 freeze합니다. Source는 해당 immutable scope 안이어야 하고 Work artifact/Superseded는 application 범위에서 제외합니다. 이 bounded enumeration만 ADR0015의 current-diff history 예외를 추가하며 unrelated history와 broad Path scope를 선택 범위로 쓰지 않습니다.
- W1과 같은 Shared path/representation 함수를 merge parent/merge 및 검증 E에 적용합니다. Shared focused/적격 export-only Closure는 Shared+Web+Native baseline, 자산·나머지 Shared src/non-src와 Design System은 Frontend, Backend source/test는 Backend package aggregate입니다. Manifest/control 복원과 자산 이동은 앞선 하한을 제거하지 못합니다. Invalid authority는 실패하고 legal classification uncertainty만 repository fallback입니다.
- Current four datasets와 추가 refs/table/NUL union/plan을 control hash와 candidate identity에 결속합니다. Work와 Closure E 준비의 실행 plan을 고정하고 common checks, 동일 literal command와 install을 한 invocation에서 합칩니다. 강제 consumer checks, 추가 export probe, fail-fast, application ROOT env 제거를 유지합니다. Direct quick의 application-none, direct full의 forced Frontend/Backend 각 한 번, 기존 public CLI/mode/exit는 보존합니다.
- Clean `HEAD == E`에서 private preparation API는 exact refs/targets/literal argv 계획만 만듭니다. Main/Verifier가 각 명령 전후 identity/control을 확인해 실제 검증한 다음 기존 evidence에 기록합니다. 없는 Pass, 새 pending-closure state 또는 public mode를 만들지 않습니다. 완성된 Closure의 최종 local/CI check는 [SDD](../harness/sdd.md#closure)의 완료 문서 gate이며 historical 검사 목록을 다시 실행하지 않습니다.
- Main은 focused feedback, Verifier는 담당 검사/AC의 독립 검증, Reviewer는 계약과 검사 충분성/근거 및 필요한 gap 재검사를 맡습니다. 모든 역할에 전체 suite를 일괄 요구하지 않으며 검사 단계와 완료 기록 검증의 책임을 구분합니다.
- No-marker Approved의 explicit plan/full은 Work 또는 Closure E 검증에서 실제 수행합니다. Unchanged no-marker Draft/Ready는 inert corpus로만 보존하고 새 approval/reapproval은 선언을 요구합니다. Marker 삭제 downgrade와 completed/static evidence rewrite를 허용하지 않습니다.

## Consequences

Closure는 해당 feature의 합쳐진 실제 영향과 통합 AC를 검증하며 unrelated application 검사를 자동 추가하지 않습니다. 필수 실제 검사와 독립 역할 확인은 E에 결속하며 최종 gate는 완료 기록의 정합성을 확인합니다. Sentinel command counts, local duration과 CI duration은 구분하고 시간 단축을 보장값으로 표현하지 않습니다.

이 ADR은 ADR0015의 유일한 history 예외, ADR0016의 무조건적인 Closure actual full 및 ADR0019의 W2 전 Closure/declaration 유보 조항만 forward-supersede합니다. 기존 ADR, completed evidence, Backend Work selector, product code, workflow/required checks와 외부 실행 승인 경계는 보존합니다.
