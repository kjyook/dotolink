# ADR 0033: 앱 검사 입력 동일성으로 PR 검증 재사용

Status: Accepted
Date: 2026-10-11

## Context

승인 Spec은 ADR 0031의 PR-head 전체 tree와 actual squash tree equality만 앱별 입력 equality로 전향 대체합니다. 문서·production infra 등 앱 검사와 무관한 차이에도 기존 판정은 `fallback_tree`였습니다. 과거 판정과 completed evidence는 당시 계약에 맞는 역사적 근거로 보존합니다.

## Decision

- Whole-tree equality는 fast path입니다. 서로 다를 때만 `ci-application-inputs.mjs`가 독립 확인한 두 endpoint의 완전한 inventory를 비교합니다. PR 변경 목록·push diff·merge-base 비교는 source equality가 아닙니다.
- 기본 입력은 모든 tracked leaf입니다. 승인 Spec의 닫힌 비입력 표만 제외하고 남은 `(path, mode, blob OID)`를 UTF-8 byte order로 비교합니다. 공통 canonical 문서·명시적 production 네 root, Backend의 Web/Native source, Frontend의 Backend Java leaf만 좁게 제외합니다. Workspace/config·SQL·Shared/Design System·Backend resources·보호 문서는 유지합니다. Frontend 세 lane 사이는 더 세분화하지 않습니다. 표 밖의 파일과 불확실한 차이는 입력입니다.
- 현재 tree는 verified OID에 대한 local `git ls-tree -r -z --full-tree`, tested tree는 독립 확인한 PR-head commit OID에서 GitHub recursive tree API로 읽습니다. Local stdout/정규화 inventory와 API JSON admission은 각각 8 MiB, inventory는 20,000 entries, path는 4096 UTF-8 bytes, Git/API timeout은 10초입니다. API JSON 한도는 parse 후 admission이며 streaming transport 한도가 아닙니다.
- Truncated·누락·중복·invalid path/mode/OID·overflow, symlink/submodule/비일반 leaf가 어느 inventory에든 있으면 부분 비교는 실패합니다. API tree-parent를 검사하고 기존 mode 변경과 file/directory 충돌은 제외보다 먼저 거부합니다. Rename은 삭제+추가이며 양쪽 경로를 각각 판단합니다. Canonical Markdown 제외는 regular 100644에만 적용합니다.
- Receipt schema/layout·seven-day retention은 그대로이며 `pinpop-ci-application-control-v2`로만 새 판정을 사용합니다. Helper/표는 기존 tracked Harness control digest에 포함되고 v1 receipt는 fallback입니다. Historical base·PR/run/job/artifact·first attempt·merge 전 terminal success·24시간·loaded workflow·actual lane projection 조건은 유지합니다. API 오류는 `fallback_api`, inventory/입력 비교 실패는 `fallback_tree`이며 임의 success cache는 없습니다. 같은 invocation의 tree 조회만 공유합니다.
- Selected exact skip/fallback actual execution/final 전파, policy/selected Infra의 실제 수행, Container/PostgreSQL v1 shadow와 workflow/앱 명령은 바꾸지 않습니다. 관측은 실제 tested/actual tree와 `whole-tree|lane-inputs`를 구분하며 raw 파일·API body·credential을 남기지 않습니다.
- Helper의 full-policy 등록과 public-interface exact-control matrix·dispatcher runtime 복사·기존 fixture 입력 결속을 함께 정렬합니다. 이후 제외 경로를 읽는 소비자가 추가되면 그 변경에서 입력 복원과 회귀를 함께 수행해야 합니다. 이 표는 완전한 동적 dependency 분석이 아닙니다.

## Consequences

앱 입력은 같지만 무관한 파일이 다른 경우도 exact 후보가 됩니다. 다른 성공/control/plan 조건이 다르면 여전히 재검사하므로 구현만으로 실제 CI 생략·비용 절감을 주장하지 않습니다. 새 control의 자연 exact 최소 한 건, selected skip·matching CodeBuild 부재·policy/선택 Infra success는 이 feature Closure에서 별도 확인합니다. Whole/partial 실제 표본을 fixture와 구분하고 부분 비교 자연 표본 자체를 새 필수 gate로 추가하지 않습니다.


Rollback은 승인된 forward correction에서 whole-tree 비교·control version·회귀·현행 문서를 함께 정렬합니다. 설정 변경, 수동 CI, 인위적 표본과 기존 완료 근거 재작성은 포함하지 않습니다.
