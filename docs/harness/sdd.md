# 변경 하나가 검증을 통과하기까지

도토링크 팀은 요구사항을 합의하는 시점과 코드를 검증하는 시점을 구분한다. 이 문서는 팀에서 사용하는 절차 중 로컬 소스 검토에 필요한 부분을 옮겼다.

## 어떤 변경인지 먼저 정한다

| 분류 | 예 | 팀에서 확인하는 근거 |
| --- | --- | --- |
| small | 기존 계약 안에서 바뀌는 화면 표현이나 문서 | 바뀐 경로에 해당하는 검사, 필요한 경우 화면 확인 |
| feature | 기능 흐름, 화면, 백엔드 동작 | 승인된 명세, 완료 조건, 독립 검증 |
| contract | API 응답, 공유 타입, 개인정보 처리 경계 | 소비자 호환성, 독립 검증과 리뷰 |
| high-risk | 마이그레이션, 네트워크·배포·외부 시스템 변경 | 계약 검토, 별도 실행 범위와 승인 |

참여자는 [제품 원칙](../rules/product-principles.md)과 해당 [도메인](../rules/domains/)의 책임을 확인한다. 웹·네이티브·백엔드에서 한 변경이 서로 다른 의미를 가질 때는 [플랫폼별 규칙](../rules/surfaces/)과 공개 인터페이스를 대조한다.

## 사람과 도구의 역할

1. [Planner](roles/planner.md)는 문제, 완료 조건, 검증 방법을 정리하고 독립적으로 합칠 수 있는 작업 단위를 제안한다. [명세 양식](../specs/templates/spec.template.md)에 범위와 결정을 담고 사람이 승인한다.
2. 구현 담당자는 승인한 [작업 단위](../specs/templates/work-item.template.md)의 경로에서 코드를 변경한다. 공개 API나 저장 계약이 달라지면 명세를 다시 검토한다.
3. [Verifier](roles/verifier.md)는 실제 diff가 완료 조건을 충족하는지 확인하고, 실행한 명령·결과와 확인이 남은 항목을 구분한다. 계약과 고위험 변경은 [Reviewer](roles/reviewer.md)가 경계와 호환성을 별도로 검토한다.
4. 각 작업을 병합한 뒤 전체 완료 조건을 다시 확인하고 [리뷰 양식](../specs/templates/review.template.md)에 결과를 기록한다. 외부 시스템에 적용하는 단계는 코드 검증과 별도로 관리한다.

## 검사를 선택하는 코드

[변경 분류기](../../scripts/harness/classify-changes.sh)는 정렬된 변경 경로 목록에서 영향을 받는 플랫폼과 검사 범위를 결정한다. 웹 화면의 변경, 백엔드 테스트 변경, 앱 간 공유 계약 변경을 같은 비용으로 검사하지 않아도 되도록 한 설계다. [공유 코드 검사 선택](../../scripts/harness/select-shared-checks.mjs)과 [백엔드 검사 선택](../../scripts/harness/select-backend-checks.mjs)에 구체적인 분기 조건이 있다.

팀 저장소의 전체 검증기는 비교 기준 커밋과 현재 후보를 묶어 결과를 기록한다. 공개 스냅샷에서는 [분류기 회귀 테스트](../../scripts/harness/tests/classifier.sh)가 합성 경로를 입력해 독립적으로 실행된다.

```bash
pnpm run harness:classifier
```

[작업 절차](../../.agents/skills/)와 [도구별 역할 설정](../../.codex/agents/)에서 같은 규칙이 실제 개발 도구에 어떻게 연결되는지도 확인할 수 있다.
