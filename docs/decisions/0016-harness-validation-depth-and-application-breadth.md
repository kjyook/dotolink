# ADR 0016: Harness Validation Depth And Application Breadth

## Status

Accepted

## Date

2026-09-02

## Context

ADR 0015의 runtime은 full validation depth를 항상 frontend/backend aggregate와 결합하고 Backend scoped profile을 전체 `be:check`로 실행했습니다. Harness control correction은 unrelated Backend baseline에, Backend test correction은 Harness full-policy baseline에 서로 묶여 독립적으로 검증할 수 없었습니다. Current-diff authority와 direct full aggregate는 유지하면서 validation의 엄격함과 application 실행 범위를 분리할 필요가 있습니다.

Backend test helper는 paired test 외의 same-package direct test consumer에 영향을 줄 수 있지만 범용 dependency graph 없이 non-test와 indirect/transitive completeness를 증명할 수 없습니다. Work gate는 보수적으로 증명 가능한 direct-test 범위만 선택하고 source-free closure가 aggregate completeness를 소유해야 합니다.

## Decision

- Validation depth `quick|scoped|full`과 application breadth `none|focused|aggregate`는 frozen current diff에서 독립적으로 계산합니다. Mixed candidate는 각 축의 안전한 최대값을 사용합니다.
- Empty/docs-only는 `quick+none`, application source와 active lifecycle artifact는 scoped depth, Harness/rule/ADR/agent/template-only는 `full+none`, workspace/infra/unknown은 `full+aggregate`입니다. Direct quick은 breadth `none`, direct scoped는 classified breadth, direct full은 repository aggregate입니다.
- Full depth는 active/nonterminal corpus, terminal immutability, parity와 reduced policy를 뜻하며 application aggregate를 암시하지 않습니다. Breadth `none`은 install과 application command를 실행하지 않습니다.
- Backend `focused`는 current candidate에 regular file로 존재하며 path/package/filename과 single package-private top-level class가 일치하는 exact test selector만 사용합니다. Package-private helper는 exact paired test가 같은 candidate에서 함께 바뀌었을 때만 eligible하며 dispatcher가 한 번 고정한 bounded same-package test snapshot에서 helper identifier를 code token으로 직접 참조하는 valid test consumer를 함께 선택합니다.
- Focused Backend는 pnpm install 없이 repository wrapper를 한 번 호출하고 sorted exact selector마다 `--tests <FQCN>`을 반복합니다. Package 또는 method wildcard, feature-private selector map과 cross-package/transitive dependency graph를 사용하지 않습니다.
- Backend main/build/resource/config, 삭제·rename·nonregular, public/unmatched/helper-only/malformed seed, ambiguous snapshot과 cap 초과는 Backend aggregate `be:check`로 승격합니다. Backend aggregate는 함께 선택된 Web/Native/Shared profile을 보존하고 repository aggregate만 모든 profile을 subsume합니다.
- Same-package non-test, cross-package와 indirect/transitive consumer는 focused enumeration과 aggregate trigger에서 제외합니다. Focused Pass는 affected-test completeness나 closure readiness가 아니며 latest-base source-free closure의 actual `harness:full`만 이 residual 범위를 검증합니다.
- Dispatcher의 four source-aware NUL membership과 paired-helper auxiliary snapshot은 해시로 동결하며 artifact, environment, public CLI 또는 PR metadata가 breadth, profile, command나 selector를 주입할 수 없습니다.
- 이 결정은 ADR 0015의 forced full-depth/application-aggregate coupling과 literal `backend-v1=be:check` profile만 supersede합니다. ADR 0015의 current-diff authority, lifecycle, candidate identity, public commands, exact mode line/exit contract와 direct full repository aggregate는 유지합니다.

## Consequences

- Harness/control work는 `harness:check`의 full lifecycle/corpus/policy를 유지하면서 unrelated application baseline을 실행하지 않을 수 있습니다.
- Eligible Backend test work는 bounded exact tests를 한 invocation으로 검증하고, 불명확한 changed seed는 aggregate로 fail-safe합니다.
- Focused work merge 뒤 closure 전까지 non-test 또는 indirect/transitive regression이 남을 수 있는 residual risk를 명시적으로 수용합니다. Closure actual full과 aggregate verifier/reviewer가 이를 해소합니다.
- Direct `harness:full`의 frontend/backend aggregate 의미와 fail-fast 결과는 바뀌지 않습니다.
