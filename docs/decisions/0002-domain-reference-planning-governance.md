# ADR 0002: Domain Reference Planning Governance

## Status

Accepted

## Date

2026-07-21

## Context

PinPop feature planning에서 raw source, evidence, extraction draft, canonical place/event, user-private card와 sharing projection의 책임이 섞이지 않도록 `docs/rules/domains/`에 Proposed Domain Reference를 두었다. Reference만 존재하고 planning entrypoint, spec schema와 validator가 이를 요구하지 않으면 새 spec이 도메인 경계를 생략하거나 임의 domain 이름을 사용할 수 있다.

Governance 도입 시점에는 이미 Approved 상태인 spec이 두 개 있다. Approved spec의 metadata와 canonical section을 직접 바꾸면 승인 snapshot 불변성과 work/closure lifecycle을 깨므로 새 schema를 소급 적용할 수 없다.

## Decision

- 모든 새 spec-gated planning은 `docs/rules/domains/README.md`와 affected domain reference를 검토한다.
- 새 spec은 `Affected domains`, `## Domain Impact`, `## Domain Review`를 사용한다.
- Canonical domain slug와 exact reference는 README catalog에서 파생한다.
- Domain references에는 README가 항상 포함되며 affected domain별 문서가 정확히 포함된다.
- Handoff는 `source -> target`으로 기록하고 양 endpoint를 affected domain에 포함한다. Handoff가 없으면 구체적 비영향 이유를 기록한다.
- Deviation은 없으면 `None`, 있으면 결정, 이유, 영향 domain과 이 spec 또는 accepted ADR의 authority reference를 기록한다.
- 현재 10개 domain의 planning reviewer는 모두 stable actor `diwoni`다. `Ready`에는 assignment가 필요하고 `Approved` 이상에는 `Pass`와 concrete evidence가 필요하다.
- `Affected domains: none`은 README 검토와 구체적 비영향 이유를 요구하며 reviewer assignment/result/evidence만 canonical `N/A`를 사용한다.
- Domain planning review는 work/closure의 독립 Verifier·Reviewer gate를 대체하지 않는다.
- Domain Reference는 Proposed planning input이며 Approved feature spec, accepted ADR, product/surface rule과 current-state보다 낮은 권위를 가진다.
- CBT는 Caption, Body, Visible Text의 coverage와 provenance를 보존하는 evidence bundle이며 threshold, promotion gate 또는 access entitlement가 아니다.
- 새 spec의 `CBT impact`는 `Not applicable: <구체적 이유>`이거나 Caption, Body, Visible Text의 coverage와 provenance 보존 영향을 명시한다.

다음 두 spec은 이 ADR 전에 Approved됐으므로 기존 `Domains` metadata와 section shape를 closure까지 유지하는 유일한 legacy allowlist다.

- `common-map-style-and-poi-buildings`
- `domain-reference-planning-governance`

Validator는 위 두 slug 외의 spec이 legacy `Domains` shape를 사용하면 거부한다. Legacy spec을 변경해 새 계약을 추가하지 않으며 Reviewed 종료 뒤 변경은 새 feature slug로 계획한다.

## Consequences

- 새 spec은 도메인 책임, handoff와 deviation을 승인 전에 명시해야 한다.
- Repository-only 변경도 Domain Reference 검토 여부와 비영향 이유가 남는다.
- Existing Approved spec의 lifecycle 불변성을 보존하면서 새 schema를 fail-closed로 활성화할 수 있다.
- Domain catalog, reviewer assignment 또는 schema를 바꾸려면 후속 contract spec 또는 ADR과 validator fixture 갱신이 필요하다.
