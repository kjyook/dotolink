# Tavily 이미지 wire contract fixtures

- 확인일: 2026-10-13
- 공개 schema 출처: [Extract](https://docs.tavily.com/documentation/api-reference/endpoint/extract), [Search](https://docs.tavily.com/documentation/api-reference/endpoint/search)
- 공식 schema에 맞춘 fixture이며 실제 서비스 응답을 캡처한 자료가 아니다. 외부 provider를 호출하지 않았다.
- URL·상호·본문·점수·시간과 설명은 독립 합성 값으로 대체했다. 실제 credential·서명·식별값은 없다.
- Extract의 `results[].images`는 URL 문자열 배열이다. Search의 페이지별 `results[].images`는 URL 및 선택적 description을 가진 object 배열이다.
- Search 최상위 images는 특정 채택 페이지에 결속되지 않으므로 사용하지 않는다. Description 생성 옵션을 요청하지 않으며 이미 반환된 값만 검사한다.
- Markdown 이미지가 없는 결과, Extract batch의 역순 응답, 페이지별 후보 연결과 명시적 제외 URL의 재유입을 테스트한다. 배열의 순서는 품질이나 본문 순서를 증명하지 않는다.

Markdown·오류·서명 sentinel 경계 사례는 Java 테스트 내부의 별도 합성 입력이다.
