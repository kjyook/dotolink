# ADR 0033: Native stack page navigation

Status: Accepted
Date: 2026-10-11

## Context

Native 하위 화면의 iOS 기본 뒤로가기는 기존 `<` 버튼과 iOS edge swipe의 완료·부분 취소를 같은 feature leave 의미로 연결한다. 기존 App의 conditional presentation과 상세 화면의 수제 touch/Animated 이동만으로는 retained parent와 native interactive cancellation을 함께 보장할 수 없었다. W1은 이 migration을 dependencies·host·모든 대상 page·회귀 검사와 함께 병합했다.

## Decision

### Presentation과 domain 소유권

`App.tsx`와 `src/app/native-page-stack.tsx`가 독립 NavigationContainer/native-stack을 조합한다. 공통 `components/layout/page-navigation.ts`의 PageStack·PageNavigation·PageBackPolicy port를 feature public entry에 주입하며 feature는 navigator 내부나 다른 feature 내부를 import하지 않는다. [ADR 0007](0007-frontend-feature-module-and-presentation-boundaries.md)의 root composition 경계와 [ADR 0010](0010-backend-auth-authority-and-opaque-session.md)의 Auth authority를 유지한다.

Stack은 feature가 수락한 page presentation과 의미상 부모 관계의 projection이다. Opaque memory route key와 고정된 page identity로 부모 화면을 유지하며 별도 domain history를 만들지 않는다. Course order→places는 places를 직접 방문하지 않은 편집 진입에서도 성립하고, MyHome shop/editor·quests/shop 및 non-idle 요청 복귀는 기존 controller 결정을 따른다.

### 대상과 플랫폼 경계

Native iOS push 대상은 보관함·방문 목록·지도 검색의 전체 저장 장소 상세, 지도 pin의 `renderSummary` 전체 상세, 알림 및 권한 설정, MyHome avatar/room/shop/quests/visits, Course places/order/course/schedule/date다. 상세에서 설정을 열면 Detail→Settings→Detail로 복귀한다. Primary tabs, Auth 닫기, inbox toggle, tutorial, extraction·URL Preview·후보·비교 presentation과 legacy 세로 MapPlaceSheet는 기존 소유권을 유지한다.

Host는 iOS 기본 native animation과 가장자리 gesture를 사용하고 full-screen gesture를 끈다. 기존 custom header만 표시하며 `<`와 접근성 escape는 같은 Back port를 호출한다. Android는 기존 feature presentation과 hardware Back/overlay 우선순위를 유지한다. MyHome pending에서 header/iOS gesture는 비활성이고 Android의 기존 returnHomeWithPending은 유지된다.

### 완료·취소·guard와 owner

실제 router에서 route가 제거되고 retained parent의 arrival transition이 확인됐을 때만 feature Back과 예약된 disposal을 한 번 실행한다. Gesture 시작·취소·단순 blur는 domain leave나 cleanup/focus를 commit하지 않는다. `usePreventRemove`와 gesture availability로 dirty/confirmation/pending/overlay guard를 native pop 전에 적용하며 취소·중복·late confirmation을 generation과 현재 top route로 차단한다.

Auth의 안정적인 session lineage인 notificationPrincipalEpoch를 presentation owner key로 사용한다. Background에서 바뀌는 private binding epoch를 React key로 사용하지 않으며 AppState pause로 retained view의 활동을 별도로 차단한다. Owner 교체·logout·unmount에는 기존 private-state invalidation과 stale callback fencing이 우선한다. Navigation은 인증 권한이 아니고 기존 logout→login, policy 복귀와 tutorial 계약을 바꾸지 않는다.

Map root·camera·선택 요약은 전체 상세 뒤에도 유지한다. Pop을 새 지도 진입으로 세어 GPS·route POST·provider restart를 시작하지 않는다. Completed return의 focus는 살아 있는 parent에 한 번만 전달하며 취소나 visibility 변경만으로 전달하지 않는다.

### 의존성과 데이터

W1 lockfile은 `@react-navigation/native` 7.5.0, `@react-navigation/native-stack` 7.20.0, `react-native-screens` 4.26.2를 고정한다. Expo 57/RN 0.86/React와 기존 safe-area 5.7 계열, production entrypoint/plugin/manifest는 유지한다. Navigation history는 process-memory에만 존재하고 credential·raw 위치·URL·draft·mutation body·receipt·controller를 route params에 넣거나 persistence/analytics로 내보내지 않는다. Cold start는 기존 bootstrap을 따른다.

## Consequences

iOS는 native retained page와 interactive Back을 사용하고 각 feature는 기존 저장·권한·요청·draft 결정의 소유권을 유지한다. Header와 OS Back의 guard를 동일한 port로 연결해야 하며 새 page를 추가할 때 의미상 부모와 owner/visibility 경계를 함께 정의해야 한다. Retention 자체가 active 작업이나 데이터 조회를 허용하지 않는다.

W1의 production composition/controller/adapter 자동 회귀와 disposable generated project의 iOS Release simulator unsigned build·Android debug compile이 성공했다. Native compile 근거는 실제 동일 입력에 한정해 재사용했고 통합된 App은 fresh regression으로 확인했다. 사용자 지시에 따라 agent 수동 OS/UI/접근성 검사는 완료 gate에서 제외했다. 사용자가 확인한 상세 edge 완료·부분 취소는 해당 화면의 보조 관찰이며 모든 page·최종 candidate·VoiceOver·실기 품질의 보증이 아니다. 실제 provider/GPS/APNs/계정 호출이나 배포는 수행하지 않았다.

Rollback은 migration source와 dependencies를 일관되게 되돌리는 forward revert다. 기존 preference·feature data·session과 historical spec/ADR을 삭제하거나 reset하지 않는다.
