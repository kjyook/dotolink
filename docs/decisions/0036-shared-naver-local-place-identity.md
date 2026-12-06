# ADR 0036: 공용 Naver Local 장소 식별과 개인 binding 분리

Status: Accepted
Date: 2026-10-16

## Context

Approved Naver 전환 spec D9는 동일 Local 상호·전체 주소의 기본정보를 사용자 간 재사용해야 한다. 기존 owner-private UUID와 개인 카드·방문·보상은 사용자 권한 경계이며 공용 key로 재키잉하지 않는다. ADR0035의 기존 개인 snapshot과 replay는 유지한다.

## Decision

- Backend가 Local의 markup/entity 정리를 마친 상호·선택 주소를 고정 NFC/Unicode 공백 규칙으로 정규화한다. 도로명 우선·지번 대체와 namespace `a9c53fc7-cf96-5c1e-acfb-09c59f213909`의 UUIDv5를 사용한다. 명시한 compact JSON tuple 외의 owner·epoch·좌표·listing ID·관측 시각을 hash하지 않는다.
- V30의 `naver_public_places`와 immutable `naver_public_place_observations`는 Local 기본 projection과 해당 원출처의 권리만 가진다. SNS 설명·검색어·owner/card/job/proof·방문·보상은 저장하지 않는다. pointer는 관측 시각과 digest의 순서로 whole snapshot만 전진한다.
- 기존 `place_identities.id`는 내부 owner binding이다. nullable public FK와 owner/epoch/public unique가 같은 장소의 개인 카드 중복을 막는다. 동일 tuple의 유일한 legacy Local 카드만 명시적 재저장 시 lazy bind하며 복수 match·tuple/30m 충돌은 원자적으로 거부한다.
- 개인 observation의 immutable `identity_scheme` marker는 공용 삭제 후에도 자기 권한 유효 tuple로 같은 공개 UUID를 재계산하게 한다. 공용 FK의 `ON DELETE SET NULL`은 해당 열만 비우며 개인 카드·source·방문·경제를 cascade하지 않는다. NULL marker의 과거 snapshot은 v4/OWNER_PRIVATE_V1 그대로다.
- 공용 재사용은 `SHARED_PROJECTION_REUSE`를 포함한 현재 account/app/rights revision·field allowlist와 `min(observedAt+24h,validUntil,retentionDeadline)`을 모두 만족해야 한다. TTL은 개인 카드 표시 기한을 바꾸지 않으며 조회가 기한을 연장하지 않는다.
- 주소형 Tavily 결과는 이름 발견에만 사용한다. 최대3 distinct 이름을 Local로 각1회 확인하고 건물/지점 검증 후 최대5개의 Local 후보를 내린다. SERP의 Place 링크는 동일 블록과 최종 tuple의 유일한 대응일 때만 개인 proof에 결속하고 공용 snapshot에 승격하지 않는다.
- 공개 계약은 `neutral-v2`와 명시한 새 wrapper/AEAD purpose로 닫는다. v1 private reader·동일 committed request replay를 유지하되 old signed result/proof를 새 UUID·목적으로 해석하지 않는다. metadata-only job/notification과 placeId 없는 walking 응답은 유지한다. Native는 principal/profile/epoch/contract를 completion/cache/retry 경계에 결속한다.

## Consequences

같은 provider tuple은 사용자와 replica가 달라도 같은 공용 UUID를 사용한다. 네이버가 상호·주소를 바꾸면 새 UUID이며 listing alias로 과거 cache를 자동 승계하지 않는다. UUID는 접근 권한이 아니며 개인 데이터는 계속 owner/card 검사를 거친다. 상세 추출·Web 전환·실제 provider 활성화는 이번 Work 밖이다. W4가 V1~V30 packaging과 공용/private 권리 cleanup inventory를 완성한다. 소스·합성 검사는 실제 이용 권한이나 배포 완료의 근거가 아니다.
