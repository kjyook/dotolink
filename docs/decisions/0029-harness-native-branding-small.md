# ADR 0029: Bounded Native Branding Small Admission

## Status

Accepted

## Date

2026-10-01

## Context

앱 표시명·아이콘만 바꾸는 Native 유지보수가 root config/plugin 위치 때문에 small에서 차단됐다. Approved `harness-native-branding-small`은 파일 전체 허용 대신 고정된 표시 값만 비교한다.

## Decision

- `app.json`의 `expo.name`, `expo.icon`, `expo.android.adaptiveIcon.foregroundImage`, `backgroundImage`, `expo.web.favicon`만 허용한다. `backgroundImage`만 선택적으로 추가·삭제하고 나머지 네 leaf·부모와 모든 다른 구조·값은 유지한다. UTF-8/JSON 오류와 decoded duplicate member를 거부한다.
- `withPinPopShareIngestion.cjs`의 기존 extension/host CFBundleDisplayName 두 문자열, `ShareViewController.swift`의 기존 rejected 로그인 안내 이름 prefix만 허용한다. 세 slot을 제외한 원문은 byte-identical이다. 다른 plugin/Swift 경로나 코드 구조 변경은 이 예외가 아니다.
- 이름은 앞뒤 공백 없는 1–64 Unicode code point의 문자·결합 문자·숫자·ASCII space·`.`·`_`·`-`다. 문자열 탈출·template/Swift 보간·XML markup은 허용하지 않는다. 아이콘은 `./assets/` 아래 canonical local PNG이고 URL·traversal·percent encoding·wildcard·query/fragment·control/backslash를 금지한다. 각 snapshot의 참조 asset은 regular여야 한다.
- 세 exceptional file은 V/HEAD/index/current 모두 existing regular `100644`여야 한다. 추가·삭제·rename·mode·nonregular는 제외하고 기존 snapshotReader의 ancestor symlink 및 조회 오류 경계를 유지한다. 나머지 JSON 구조/원문은 모든 snapshot에서 동일해야 한다.
- Explicit lifecycle 우선, 기존 small 경로, 나머지 Approved/Planned Work, frozen dataset·content/secret/identity와 실제 소비자 검사를 유지한다. 기존 Native profile을 재사용하며 새 helper·mapping·CLI/env·label·승인 예외 선언을 도입하지 않는다.

## Consequences

ADR 0025의 root config 및 경로 밖 source 제외를 위 세 exact-content 예외에 한해 forward-supersede한다. ADR 0027의 소비자/unknown 정책, 승인 targets와 완료 evidence는 그대로다. 표시 값만의 변경도 final harness:check 및 실제 앱 확인을 수행한다. 이름·아이콘 외 계약 변경은 small이 아니다.

범위를 인식할 수 없는 구조 변화는 기존 Work 경로로 처리한다. 문제가 생기면 세 예외를 제거하여 이전 admission으로 복귀하며 완료 small PR에 artifact를 소급 생성하지 않는다.
