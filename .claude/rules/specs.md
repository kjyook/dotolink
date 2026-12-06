---
paths:
  - "docs/specs/**"
  - "docs/rules/domains/**"
  - "scripts/harness/validate-specs.sh"
  - "scripts/harness/validate-work-items.sh"
---

# Spec Rule Loader

Spec 작업에서는 다음 문서를 읽습니다.

- `docs/harness/sdd.md`
- `docs/specs/README.md`
- `docs/specs/templates/spec.template.md`
- `docs/specs/templates/work-item.template.md`
- `docs/specs/templates/review.template.md`
- `docs/rules/domains/README.md`
- affected domain의 `docs/rules/domains/<domain-slug>.md`

새 spec은 `Affected domains`와 `## Domain Impact`에 exact reference, handoff, deviation과 CBT 영향을 기록합니다. Domain reviewer 배정·Pass는 요구하지 않습니다. `## Domain Review`는 Domain Impact와 Implementation Plan 사이의 선택적 기록이며 승인 권위가 없습니다. 기존 Approved 기록은 Work/Closure에서 그대로 보존합니다.
