# ADR 0025: Small Frontend Maintenance

## Status

Accepted

## Date

2026-09-10

## Context

기존 계약 안의 UI 유지보수도 application source 및 Shared surface라는 이유로 spec/work/closure를 요구했다. Approved `harness-small-frontend-changes`는 문서 절차를 줄이고 실제 영향 검사는 유지하도록 승인했다.

## Decision

- 분류는 [SDD의 Change Classes](../harness/sdd.md#change-classes)에 통합한다. 기존 계약 안의 프론트 표현·내부 interaction·UI 타입·토큰·helper는 small로 유지보수하고 나머지는 기존 spec-gated 하한을 적용한다.
- Explicit lifecycle artifact가 없는 허용 frontend source는 Work scope 추론 전에 기존 small phase로 받는다. 새 class, marker, PR label, 문서나 public CLI/env를 만들지 않는다.
- Main이 의미를 판단하고 단일 PR에 변경·검증 근거를 남긴다. CI는 경로·representation·explicit artifact lifecycle과 기존 실제 app 검사를 확인한다. 같은 UI diff의 정상 small과 계약 변경·Work evidence 누락을 자동으로 완전히 구분한다는 보장은 두지 않는다.
- Source-only small Pass는 진행 중 Approved Work의 완료 근거가 아니다. 해당 Work의 승인 targets·AC·역할 검증과 explicit Work final gate를 유지한다.
- 기존 blanket 금지와 복사된 하한을 삭제·대체하고 PR의 canonical metadata 복사 요구를 줄인다. Reviewed UI 상세는 후속 small로 유지보수할 수 있지만 historical artifact를 다시 쓰지 않는다.

## Consequences

ADR0001의 무조건적인 Web/Native/Shared 하한 및 ADR0015 lifecycle의 모든 application source Work 귀속을 SDD의 small 범위에서 forward-supersede한다. 기존 accepted ADR·완료 artifact, spec-gated schema, ADR0016/0019/0020의 검사·target 및 ADR0024의 문서 inventory/Closure 근거는 보존한다.

Main의 의미 오분류와 Shared focused 검사의 runtime 범위 한계는 남는다. 문제가 확인되면 후속 승인된 Harness 수정에서 small admission을 좁히거나 제거하며 과거 small에 spec/work evidence를 소급 만들지 않는다.
