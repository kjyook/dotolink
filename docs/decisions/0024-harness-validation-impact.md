# ADR 0024: Document impact and Closure evidence

Status: Accepted
Date: 2026-09-10

## Context

Approved `harness-validation-impact`는 문서마다 반복하는 전역 Git 조회와 무관한 feature 문서 때문에 Closure 근거를 다시 만드는 비용을 함께 줄입니다. #681은 다른 spec 문서가 develop에 먼저 병합되면서 로컬 성공 이후 SHA 정합성 검사에 실패했습니다.

## Decision

- 하나의 invocation-owned inventory가 문서 경로/type/sibling, source representation, 변경된 완료 기록 불변성과 source-only Work 탐색 metadata를 제공합니다. 일반 상세 검증은 관련 feature 전체 Work graph와 기존 typed reference를 따르며 execution의 Feature slug/Spec ref와 역방향 소비자를 포함합니다. 임의 prose/link dependency를 만들지 않습니다.
- 공통 validator/schema/template/규칙 변경, 참조 불확실성과 explicit/repository/legacy full은 해당 실제 검증 단계에서 전체 corpus를 검사합니다. 완료된 Closure는 현재 feature의 완료 문서를 검사하고 역사적 참조는 E에서 읽습니다.
- Marker/no-marker Closure는 시작한 clean E에서 검증·재개합니다. E는 V의 ancestor이며 D의 trusted first-parent history에 있어야 합니다. E의 Approved/live Implemented snapshot, actual Work merge 계보와 현재 feature 완료 delta를 확인하며 B의 변경 경로·관련성을 판정하지 않습니다.
- 다른 feature의 upstream 문서 전체를 E..D로 열거하거나 exact-D view에서 다시 검증하지 않습니다. A 완료 artifact 충돌과 잘못된 ref/type/계보·candidate drift는 실패하지만 최신 D 준비로 복구하지 않습니다.
- E에서 필수 검사·통합검사와 독립 역할 확인을 완료합니다. Final local/CI는 [SDD](../harness/sdd.md#closure)의 source-free 완료 문서 gate이며 E 명령의 실행·진위·완전성을 자동 증명하지 않습니다. Historical 검사·fixture·install을 반복하지 않으며 CI bootstrap install은 별도입니다.

## Consequences

Closure 시작 기준 고정은 기존 문서-only 예외와 latest-D fallback을 대체합니다. 기존 E 검증 기록과 실제 actor/시각을 유지하며 최신 D 제품 상태의 성공으로 주장하지 않습니다. Work/small·직접 full·외부 실행 검증 및 과거 완료 artifact는 보존합니다. 문제 시 승인된 후속 수정으로 완료 경로를 중단할 수 있습니다.
