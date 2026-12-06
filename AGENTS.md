# 도토링크 개발 하네스

팀의 개발 절차는 [명세와 검증](docs/harness/sdd.md)에 정리했다. 도구별 설정은 이 절차에 맞춰 역할과 실행 순서를 연결한다.

- [제품 원칙](docs/rules/product-principles.md)과 [도메인 책임](docs/rules/domains/README.md)을 먼저 읽는다.
- 구조와 인터페이스를 바꾸는 변경은 [아키텍처](docs/architecture/current-state.md), [설계 결정](docs/decisions/), [플랫폼별 규칙](docs/rules/surfaces/)을 대조한다.
- [명세와 작업 양식](docs/specs/templates/)에 완료 조건을 담고, 구현 뒤에는 [검증·리뷰 역할](docs/harness/roles/)에 따라 결과를 기록한다.
- [워크플로 스킬](.agents/skills/)과 [에이전트 설정](.codex/agents/)은 팀이 역할을 나누는 방식의 구현 예다.

공개본에서 직접 실행할 수 있는 검사와 필요한 도구는 [README](README.md)에 있다.
