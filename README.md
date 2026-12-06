# 도토링크 · DotoLink

인스타그램에서 가 보고 싶은 식당을 발견하면 게시물을 도토링크로 공유합니다. 게시물에서 찾은 장소를 골라 보관함에 저장하고, 외출할 때 지도에서 다시 찾아 도보 경로를 확인할 수 있습니다. 3인 팀이 만든 서비스입니다. [App Store](https://apps.apple.com/kr/app/id6819843090) · [Google Play](https://play.google.com/store/apps/details?id=com.sm17.dotolink)

| 공유 메뉴에서 도토링크 선택 | 저장한 장소를 모아 보는 보관함 | 지도에서 가까운 장소 찾기 |
| :---: | :---: | :---: |
| <img src="frontend/apps/native/src/features/notification-education/assets/share-setup-poster.png" width="215" alt="공유 메뉴 사용 안내"> | <img src="frontend/apps/native/src/features/share-tutorial/assets/tutorial-a-archive-phone.png" width="180" alt="앱 튜토리얼의 보관함 화면"> | <img src="frontend/apps/web/marketing/landing-v2-1/assets/canva-map.webp" width="165" alt="서비스 소개에 쓰인 지도 화면"> |

## 제가 맡은 일

저는 사용자가 링크를 공유해 장소를 저장하고, 지도에서 다시 찾아 길을 안내받기까지의 흐름을 주로 개발했습니다. 카카오 연결 해제와 회원 탈퇴 처리도 설계하고 구현했습니다. 이 저장소는 팀이 함께 만든 제품의 공개 스냅샷이며, 코드의 개발 이름은 **PinPop**입니다.

| 코드에서 따라갈 흐름 | 읽어볼 곳 |
| --- | --- |
| 다른 앱에서 공유한 링크가 들어오면 어떤 화면으로 이어지는가 | [네이티브 공유 진입점](frontend/apps/native/src/features/share-intent/share-entry.ts) · [미리보기 제어](frontend/apps/native/src/features/share-intent/share-preview-controller.ts) |
| 사용자가 고른 장소를 어떻게 저장하고 지도에 표시하는가 | [장소 저장](frontend/apps/native/src/features/place-candidate-selection/saved-place-save-controller.ts) · [저장 장소 지도](frontend/apps/native/src/features/map/saved-place-map-host.tsx) |
| 현재 위치 사용 동의와 도보 경로 요청을 어떻게 연결하는가 | [도보 경로 처리](frontend/apps/native/src/features/map/saved-place-walking-route-runtime.ts) · [상태 전이 테스트](frontend/apps/native/src/features/map/saved-place-walking-route-runtime.test.ts) |

## 카카오 연결 해제 요청을 놓치지 않으려면

사용자가 카카오에서 앱 연결을 끊으면 서버는 짧은 기한 안에 응답하면서 계정과 세션을 정리해야 합니다. 처음 검토한 구조는 수신 사실을 DB에 기록하고 응답한 뒤 Worker가 삭제하는 방식이었습니다. 하지만 DB가 지연되면 첫 기록부터 늦어집니다. 정상 요청도 기록과 삭제를 위해 DB를 두 번 거쳐야 했습니다.

구현에서는 삭제 트랜잭션을 먼저 시도합니다. 1.25초 안에 끝나면 큐를 거치지 않습니다. 잠금 경합이나 지연이 생기면 남은 응답 시간 안에서 큐로 넘기고 브로커의 수신 확인을 기다립니다. Worker는 삭제가 커밋되거나 동일 이벤트가 이미 처리됐음을 확인한 뒤 메시지 처리를 완료합니다. DB와 브로커가 모두 실패했을 때는 외부 프로토콜 응답과 내부 처리 성공을 구분합니다. [서비스 구현](backend/src/main/java/com/pinpop/auth/application/service/account/UnlinkEventService.java) · [RabbitMQ Worker](backend/src/main/java/com/pinpop/auth/worker/account/RabbitUnlinkListener.java)

설계의 대가는 처리 경로가 둘이 된다는 점입니다. 두 경로의 결과가 어긋나지 않는지, 큐로 한 번만 넘기는지, 커밋 전에 완료를 알리지 않는지를 테스트에서 확인할 수 있습니다. [서비스 테스트](backend/src/test/java/com/pinpop/auth/application/service/account/AccountSecurityServiceTest.java) · [메시지 전달 테스트](backend/src/test/java/com/pinpop/auth/infrastructure/messaging/account/RabbitUnlinkContractTest.java) · [계정 삭제 설계 결정](docs/decisions/0012-account-withdrawal-and-kakao-unlink-consistency.md)

## 팀이 변경을 검증하는 방법

웹과 네이티브는 공유 코드를 사용합니다. 웹 화면 한 곳을 고쳤을 때와 두 앱이 함께 읽는 계약을 바꿨을 때 필요한 검사가 달라서, 팀은 변경 경로로 검사 대상을 선택하는 하네스를 만들었습니다.

1. **무엇을 바꿀지 합의합니다.** 설계를 바꾸는 작업은 명세에 범위·완료 조건·검증 방법을 적고, 독립적으로 병합할 수 있는 작업 단위로 나눕니다. [개발 절차](docs/harness/sdd.md) · [빈 명세와 작업 양식](docs/specs/templates/)
2. **변경에 맞는 검사를 고릅니다.** 분류기는 수정 경로를 읽어 웹·네이티브·공유·백엔드 중 영향을 받는 영역과 검사 범위를 정합니다. [분류기](scripts/harness/classify-changes.sh) · [분류기 회귀 테스트](scripts/harness/tests/classifier.sh)
3. **구현과 검증의 책임을 나눕니다.** Verifier는 완료 조건을 실제 실행 결과와 대조하고, Reviewer는 계약과 호환성을 검토합니다. [역할 문서](docs/harness/roles/) · [개발 도구에 연결한 워크플로](.agents/skills/)

## 저장소 둘러보기

| 영역 | 내용 |
| --- | --- |
| [네이티브 앱](frontend/apps/native/) · [웹 앱](frontend/apps/web/) | Expo·React Native 앱과 Next.js 정적 웹 |
| [공유 패키지](frontend/packages/shared/) · [디자인 시스템](frontend/packages/design-system/) · [앱 디자인 자산](frontend/apps/native/assets/) | 두 앱이 공유하는 타입·상태, 색상·타이포그래피, 지도 일러스트와 캐릭터 |
| [백엔드](backend/) · [계약 예시](contracts/) | Java 21·Spring Boot API와 Worker, 인증 응답 예시 |
| [제품 구조](docs/architecture/current-state.md) · [설계 결정](docs/decisions/) | 모듈 간 경계와 기술 선택의 배경 |

## 로컬에서 확인하기

Node.js 22.13.0, pnpm 11.10.0을 사용합니다. 백엔드 테스트에는 JDK 21이 필요합니다. 저장소 루트에서 실행합니다.

```bash
pnpm install --frozen-lockfile
pnpm run test:share-route
pnpm run test:unlink
pnpm run harness:classifier
pnpm run web:typecheck
pnpm run native:typecheck
pnpm run web:build
```

공유·도보 경로 40개, 카카오 연결 해제·메시지 처리 31개, 변경 분류 37개 사례를 가상 입력으로 확인할 수 있습니다. 첫 설치와 Gradle 의존성 다운로드에는 인터넷 연결이 필요합니다.

공개본에는 제품 코드, 팀 디자인 자산, 개발 규칙과 검증 코드를 담았습니다. 운영 환경·배포, 개인 데이터, 개별 작업·실행 기록과 원본 Git 이력은 제외했습니다. 운영 주소는 예시 주소를 사용하며, 일부 튜토리얼 미디어는 팀이 만든 예시로 대체했습니다. 원본 앱 전용 서체의 바이너리는 제외했습니다. DB 통합 검사와 원본 병합 이력을 대조하는 전체 하네스는 팀 환경에서 실행합니다.
