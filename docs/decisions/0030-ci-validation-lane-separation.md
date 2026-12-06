# ADR 0030: Harness와 애플리케이션 CI 실행 책임 분리

Status: Accepted
Date: 2026-10-08

## Context

단일 Harness job이 policy·Shared·Web·Native·Backend·Infra를 함께 실행하면 제품 검사 실패와 Harness 자체 실패를 job 결과에서 구분하기 어렵습니다. 승인된 ci-validation-lane-separation은 검사 선택·coverage를 유지하면서 실행 소유권을 먼저 분리합니다. 비용 절감이나 PR→develop reuse 활성화는 이번 결정의 목적이 아닙니다.

## Decision

- 기존 `Harness Check` workflow 하나에 공통 `plan`, `harness_policy`, `shared`, `web`, `native`, `backend`, `infra`와 final `harness`를 둡니다. Policy는 하네스의 승인·범위·문서·보안·parity·회귀만 소유하며 제품 앱 설치/검사와 실제 Infra smoke를 실행하지 않습니다. App/Infra는 성공한 plan에 의존하되 policy 결과에 종속되지 않습니다.
- 기존 preparation과 selector가 current-diff 하한·Approved target·focused/aggregate·legacy/full·Closure 의미를 결정합니다. 모든 worker는 event에서 직접 고정한 동일 checkout/base context와 clean HEAD를 확인하고 자체 계획을 다시 계산합니다. Producer output은 literal true/false 다섯 개와 digest뿐이며 누락·형식 오류·불일치는 실패입니다. Policy는 선택 flags와 무관하게 항상 대조하므로 false hint로 optional 검사를 숨겨도 전체가 성공하지 않습니다. Output은 명령·path·ref나 성공 증거가 아닙니다.
- CI Frontend aggregate는 closed signature로 확인한 10개 leaf를 Shared 4/Web 4/Native 2개로 나눕니다. 모든 leaf의 `TURBO_FORCE=true`, Shared focused export·양쪽 forced consumer typecheck, Backend exact selectors와 bounded Infra 실행을 보존합니다. Job 내부 순서만 유지하고 job 사이에는 전역 fail-fast나 생성물 공유를 요구하지 않습니다.
- 기존 required check ID/name `harness`는 모든 upstream 결과를 집계합니다. Plan/policy success, selected lane success와 unselected lane skipped만 허용합니다. Failure/cancel·selected skip·unexpected success·missing/malformed는 green이 아니며 final은 앱 검사를 다시 실행하지 않습니다.
- Plan/final은 GitHub-hosted Ubuntu·10분입니다. 여섯 heavy job은 기존 Medium CodeBuild label·timeout과 같은 run number의 Harness slot을 공유하여 직렬 실행합니다. 끝자리 0/3/6/9는 기본, 1/4/7은 -2, 2/5/8은 -3이며 `queue: max`와 running-job 비취소를 보존합니다. JDK 21은 Backend만, frozen install은 필요한 worker별 최대 한 번이고 Backend focused는 0번입니다. Workflow trigger·PR-head/push checkout·event base·PR first-attempt 취소·rerun 분리, runner 용량과 외부 설정은 변경하지 않습니다.
- Workflow cutover는 실제 monolithic predecessor/cutover regular 100644 bytes를 directional exact 등록합니다. 모든 frozen pair를 확인하여 reverse·unknown substantive bytes·삭제·nonregular·mode drift·중간 변경/복원을 거부합니다. 기존 concurrency-only 판정과 다른 workflow 등록은 유지하고 generic workflow allowlist는 추가하지 않습니다.
- Harness PR receipt 생성/upload와 develop decision만 제거합니다. `contents: read`는 유지하며 Harness decision 전용 권한은 사라집니다. Container/PostgreSQL workflow·shadow·공용 receipt schema/resolver/transport/보존 의미는 byte-identical하게 유지합니다. PR/develop에서 선택된 검사는 계속 실제 실행합니다.

ADR 0019의 literal Frontend wrapper 실행 단위만 CI에 한해 전향 대체합니다. Local public 네 명령·aliases의 순서/exit/install과 Closure E의 aggregate 의무는 유지합니다. ADR 0022의 policy 선택, ADR 0023의 로컬 policy reuse와 ADR 0027의 bounded Infra 계약도 유지합니다.


## Consequences

검사별 job 결과와 기본 step/command 로그로 책임·실패 위치를 구분할 수 있습니다. Worker별 checkout/preparation/install 및 queue 항목은 늘 수 있고 같은 slot을 공유하므로 병렬 가속이나 비용 절감을 보장하지 않습니다. Job wall time을 active compute로 간주하지 않습니다. 실제 split-job 성공은 current-head normal PR에서 확인하며 fixture나 unselected skip을 실제 앱/Infra 성공으로 기록하지 않습니다.

미병합 candidate는 수정·폐기할 수 있습니다. 병합 후 rollback은 별도 승인된 forward correction으로 workflow·exact 등록·회귀·현행 문서를 함께 되돌려야 합니다. 퇴역한 Harness receipt를 자동 부활시키거나 과거 실패 관측을 지우지 않습니다.
