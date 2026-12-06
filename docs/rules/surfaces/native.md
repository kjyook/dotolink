# Native Surface Rules

## Current Stack

- Expo 57
- React Native 0.86
- TypeScript, NativeWind
- TanStack Query, Zustand

## Rules

- `App.tsx`와 `src/app/**`는 screen 선택, layout, provider와 feature public entry 조합만 소유합니다. 기능 UI·model·request는 `src/features/<slug>/**`가 소유하고 `src/components/ui/**`는 app-local 공통 primitive, `src/components/layout/**`는 shell/navigation/layout입니다.
- Expo 진입점 `index.ts`는 MapTiler bootstrap과 root 등록만 유지하고 app root composition은 `App.tsx`에 둡니다.
- feature는 public entry로만 소비하고 feature 간 의존은 단방향이며 `import type`을 포함해 순환을 만들지 않습니다. 상세는 ADR 0007을 따릅니다.
- Native API, share intent, camera, photo, location 권한은 활성 spec에서 경계를 먼저 정의합니다.
- 권한은 필요한 시점에 요청하고 사용자에게 이유를 설명합니다.
- Web 전용 browser API에 의존하지 않습니다.
- Platform-specific 동작은 iOS/Android 수동 검증 항목을 명시합니다.
- 현재 Native는 기본 전체 검증 범위 밖이므로 변경한 PR에서 명시적으로 typecheck합니다.

## Verification

```bash
pnpm run native:typecheck
```

## PP-210 quality 결과와 직접 검색

`EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED=true`는 host create/retry와 extension의 `PinPopQualityExtractionEnabled` opt-in에 연결한다. 기존 receipt.v1 형식·v1 ingestion도 계속 지원하며 result reader는 v2 wrapper의 LEGACY_V1/QUALITY_V2를 판별한다. NO_CANDIDATE는 직접 찾기로 이어질 수 있고 APNs/result 조회는 provider를 다시 호출하지 않는다. Manual sheet는 Bearer requester·명시적 confirm·foreground/principal/source fence를 사용하며 일반 카카오 관측을 게시글 설명으로 복사하지 않는다. 지도는 공식 Kakao iOS2.12.19/Android2.15.2 local Expo view로 표시한다. Native build key를 plugin이 Info.plist/Android metadata에 결속하며 JS에는 configured boolean만 전달한다. 좌표·임시 ID/session/revision의4096-byte command/event만 연결하고 WebView·별도 지도 origin은 사용하지 않는다. Background/닫기/새 검색 시 SDK view를 폐기하며 module/키 없음·실패에도 목록 선택과 외부 링크는 동작한다.

이 Work의 agent 검증은 Shared·Native 가짜 runtime/component·Node loopback 자동 회귀다. simulator/simctl/Swift XCTest/XCUITest 및 수동 iOS 검증은 필수 완료 gate가 아니며 사용자가 별도로 수행한다. 자동 검사를 실제 OS/APNs/provider 성공으로 설명하지 않는다.

## Naver app-wide profile successor

Approved Naver D3는 기존 PP-210 quality boolean 의미(정확한 `true`만 QUALITY_V2)를 보존하고 explicit NAVER_V1 profile을 추가한다. Shared는 env를 직접 읽지 않는다. 같은 effective profile을 Native host·공유 extension·Web이 사용하며 새 profile은 v3 create/list/status/progress/result/retry/dismissal과 notification resolver에 결속한다. 프로필을 endpoint probe나 producer flag로 추정하지 않는다. producer-off rollback에도 기존 NAVER reader/profile을 유지한다. 실제 앱 환경 연결은 W3가 소유한다.

Cold/warm 복귀는 current principal/foreground·profile·epoch 확인 후 v3 resolver/status/result를 사용한다. 구 세대 journal/cache와 늦은 응답을 폐기하며 다른 profile로 자동 재시도하지 않는다. upstream 인증 오류는 사용자 credential refresh/logout을 실행하지 않는다. category 원문/내부 5분류와 nullable WGS84 pair를 구분해 표시하고 MapLibre는 `[lng,lat]`를 소비한다. 상세 부가정보 추출은 이번 전환의 완료 조건이 아니다.

## Naver 공용 장소 식별 successor

D9 Native requester와 host/share는 neutral-v2를 전달한다. pending body/key/header는 원 request의 contract를 유지하며 principal/profile/epoch/contract가 바뀐 completion은 버린다. 기존 설명 유지·대체 흐름과 SDK lifecycle을 유지하고 Web 구현·실기기 자동 실행은 추가하지 않는다.
