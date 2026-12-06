# ADR 0007: Frontend Feature Module And Presentation Boundaries

## Status

Accepted

## Date

2026-08-10

## Context

PinPop Web과 Native는 Front/Back 직군별 분배에서 기능 단위 개발로 전환합니다. 전환 이전 구조에서는 Map이 Web `components/map/**`·`lib/map/**`와 Native `src/map/**`에 흩어져 있었고, Map 전용 상태·접근성 model이 app-local 공통 UI primitive 경계인 `components/ui/**`에 남아 barrel로 재수출됐습니다. Native는 Expo 진입점 `index.ts`가 URL Preview feature 내부의 composition을 root component로 등록해 feature가 app root 역할을 겸했고, 그 결과 `url-preview`가 `share-intent` 내부를 import하고 `share-intent`가 다시 `url-preview` 내부 module을 `import type`으로 참조하는 양방향 의존이 있었습니다.

각 기능 구현자가 route, provider, 화면 골격과 module 경계를 매번 다시 설계하지 않으려면 소유권과 의존 방향을 먼저 고정해야 합니다. 이 ADR은 PP-108 Approved spec의 R1-R5와 R3a-R3b를 기록하며, 방향을 새로 결정하지 않고 승인된 계약을 그대로 옮겨 적습니다.

## Decision

### 소유권 경계

| Location | Responsibility |
| --- | --- |
| Web `src/app/**`, Native `App.tsx`·`src/app/**` | route/screen 선택, layout, provider, metadata와 feature public entry 조합 |
| `src/features/<slug>/**` | 기능 UI, model, request와 feature-local test |
| `src/components/ui/**` | app-local 공통 UI primitive |
| `src/components/layout/**` | shell, navigation과 layout |
| `@pinpop/design-system` | 공용 token과 cross-platform primitive |

app root는 feature request, parsing과 feature-specific model을 두지 않습니다. `components/ui`는 특정 feature 전용 model을 두거나 재수출하지 않습니다. 빈 계층은 미리 만들지 않고 실제 책임이 생길 때 만듭니다.

### Feature public entry

route와 app root가 사용하는 feature는 production public entry를 제공하고, 다른 feature와 app root는 그 entry만 사용합니다. production code는 다른 feature의 내부 파일을 직접 import하지 않습니다.

### 의존 방향

feature 사이의 production import는 단방향입니다.

- app root가 feature를 조합합니다.
- `share-intent`는 `url-preview` public entry에만 의존합니다.
- `url-preview`는 `share-intent`를 import하지 않습니다.
- `map`, `archive`, `my-info`는 다른 feature를 import하지 않습니다.
- `import type`을 포함해 어떤 형태로도 feature 간 순환을 남기지 않습니다.

URL Preview 화면의 진입 snapshot과 거부 사유 계약은 화면을 소유한 `url-preview`가 정의하고 `share-intent`가 이를 소비합니다.

### Native root 구성

Expo 진입점 `index.ts`는 MapTiler bootstrap과 `registerRootComponent` 등록만 담당하는 stable entry입니다. app root composition은 `App.tsx`가 소유합니다. 이 분리는 후속 work가 shell, provider와 route를 `App.tsx`와 `src/app/**`에서만 확장하고 bootstrap 진입점을 반복 수정하지 않게 합니다.

### Enforcement

이 경계는 code review와 기존 regression suite로 유지합니다. 새 lint plugin, architecture test runner, import mutation fixture 또는 negative fixture는 추가하지 않습니다.

## Consequences

- 기능 구현자는 route/provider/shell을 다시 설계하지 않고 자기 feature 디렉터리와 public entry만 다룹니다.
- Map, URL Preview와 share-intent의 사용자 관찰 동작, API, privacy와 request lifecycle은 이 경계 정리로 바뀌지 않습니다.
- Feature 간 결합이 필요해지면 app root composition 또는 승인된 단방향 의존으로 해결하고, 새 방향이 필요하면 spec 재승인으로 다룹니다.
- 경계 위반은 자동 gate가 아니라 review와 기존 suite로 잡히므로, 위반이 반복되면 별도 spec에서 enforcement 도입을 검토합니다.
