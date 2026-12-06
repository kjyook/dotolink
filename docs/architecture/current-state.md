# 제품 구조

이 공개본에서 코드를 읽을 때 참조할 주요 경계다. 패키지와 네임스페이스에 쓰인 PinPop은 도토링크의 개발 이름이다.

| 영역 | 책임 | 진입점 |
| --- | --- | --- |
| 네이티브 앱 | 공유 인텐트 수신, 장소 선택, 지도·도보 경로와 기기 권한 | [앱 루트](../../frontend/apps/native/App.tsx) · [기능 모듈](../../frontend/apps/native/src/features/) |
| 웹 | 정적 페이지, 보관함·저장 카드 상세와 사용자 입력 | [라우트](../../frontend/apps/web/src/app/) · [기능 모듈](../../frontend/apps/web/src/features/) |
| 공통 프런트엔드 | 웹·앱이 함께 사용하는 데이터 계약, 상태와 시각 토큰 | [shared](../../frontend/packages/shared/src/) · [design-system](../../frontend/packages/design-system/src/) |
| 백엔드 | 계정 수명주기, 링크 분석, 장소 조회·저장, 백그라운드 처리 | [기능별 Java 패키지](../../backend/src/main/java/com/pinpop/) · [테스트](../../backend/src/test/java/com/pinpop/) |

웹과 네이티브의 화면은 플랫폼별 기능 모듈이 소유한다. 공유 패키지는 두 플랫폼이 같은 응답을 해석하는 규칙을 제공한다. 백엔드는 기능별로 API·Worker 진입점과 유스케이스를 연결하고, DB나 외부 제공자에 접근하는 어댑터를 분리한다. [백엔드 의존성 결정](../decisions/0005-backend-layering-and-dependency-rules.md)과 [프런트엔드 모듈 결정](../decisions/0007-frontend-feature-module-and-presentation-boundaries.md)에 경계를 나눈 이유가 담겨 있다.
