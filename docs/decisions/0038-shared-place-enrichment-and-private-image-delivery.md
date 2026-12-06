# ADR 0038: 장소 UUID 보강 캐시와 인증 사진 전달

Status: Accepted
Date: 2026-10-22

## Context

승인된 공유 보강 spec은 같은 공개 장소의 부가정보·사진 재수집 비용을 사용자 간 공유하고 저장 직후 상세·보관함에 결과를 반영한다. ADR0035/0036의 개인 카드·권한과 기존 private V31 계약은 유지한다.

## Decision

- `(service_data_epoch, public_place_id, shared-place-enrichment.v1)`을 공용 root로 사용한다. 공개 Local tuple만 query 전용 pin으로 저장하며 SNS 원문·메모·개인 사진·private V31 결과를 승격하지 않는다. 개인 receipt에는 owner/card/request replay와 rolling quota만 둔다.
- 공유 전용 정책은 localQueryInput 및 Naver/Tavily 정보·이미지별 use/collect/실제 사용·보관 제한을 가진다. UNCONFIRMED와 명시적 NONE을 구분하며 수동 계정·증빙·digest·임의 만료일은 요구하지 않는다. preset/정규화 digest는 내부에서 생성한다. 기존 finite legacy codec은 변경하지 않는다.
- 기본 freshness는90일이며 hard deletion이 아니다. current text가 root freshness를 결정하고 text가 없을 때 이미지를 사용한다. 재수집 실패·timeout·0장은 이전 graph/사진을 유지하며 nonempty persisted image set만 원자 교체한다. 실패는 원래 anchor를 연장하지 않는다. 실제 제한·철회는 우선한다.
- 정책 apply는 application command의 exact expected revision CAS로 prepare→provider0 정산/삭제→activate한다. pending 정책은 즉시 제한하며 신규 결과 publication을 닫는다. 기존 source-use 제한·철회는 durable하게 축소해 완화 후 부활하지 않는다. API/Worker startup은 policy registry를 쓰지 않는다. 조회는 정책 fence 획득 후 같은 연결에서 repeatable read를 시작한다.
- ADR0035/기존 이미지의 공개 CDN 경계에 제한된 successor를 둔다. 새 shared image는 private prefix에 opaque UUID/version으로 저장하며 API는 소유 카드·현재 epoch·사용 제한을 검사한 후 bounded object GET을 대행한다. `private, no-store`, Authorization/Cookie Vary와 해독된 메모리 수명을 유지한다. API IAM은 shared prefix GetObject만, Worker는 쓰기/정리 권한을 가진다.
- V35는 additive이며 기존 V1–V34/checksum을 보존한다. 새 opt-in DTO/selector는 nullable textValidity와 component별 제한을 표현하고 legacy wire는 유지한다. Native는 한 coordinator로 detail/carousel/archive를 갱신한다.
- 개발자 전용 Compose만 LOCAL_VOLUME을 제공한다. API RO/Worker RW, atomic version file과 durable cleanup을 사용한다. finite 외부 retention은 capability별 차단하며90일 stale fallback은 지원한다. 전용 CLI는 자원·DB epoch·장부 유실/원격 Docker를 거부하고 원 deadline/UNKNOWN/quota를 보존한다. 일반 local/dev/prod는 default-off와 기존 S3 계약을 유지한다.

## Consequences

공용 캐시를 읽을 때도 개인 카드 권한이 필요하다. 사진 실패는 유효한 기존 사진을 지우지 않는다. 정책 변경·삭제 실패는 affected capability readiness를 닫는다. 호환 Worker로 drain 후 roll-forward하며 applied SQL rename/down migration과 shared job이 남은 old-only Worker downgrade는 허용하지 않는다. 소스/합성 검증은 live activation 증거가 아니다. 실제 cloud·공유 DB·provider 실행은 별도 승인 계약을 따른다. 승인된 개발자 로컬의 사용자 앱 동작에 의한 수집만 별도 좁은 예외다.
