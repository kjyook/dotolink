# 도토링크 백엔드

Java 21과 Spring Boot 기반 API와 Worker가 기능별 패키지로 구성되어 있다. [서비스 구조](../docs/architecture/current-state.md)와 [백엔드 의존성 규칙](../docs/decisions/0005-backend-layering-and-dependency-rules.md)에서 진입점과 어댑터의 책임을 확인할 수 있다.

저장소 루트에서 `pnpm run test:unlink`를 실행하면 외부 계정이나 DB 없이 연결 해제 서비스와 RabbitMQ 메시지 처리 계약을 검증한다. 전체 DB 통합 테스트는 별도로 관리하는 마이그레이션과 인프라 입력을 사용한다.
