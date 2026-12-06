# ADR 0004: Canonical Key Projection Freshness

## Status

Superseded by ADR 0015

## Date

2026-07-30

## Context

기존 work evidence는 `Verification base ref`와 현재 PR base의 commit ID가 정확히 같아야 했다. 검증 대상과 무관한 `develop` 전진도 base SHA를 바꾸기 때문에 branch rebase 뒤 verifier와 reviewer evidence 전체를 다시 기록해야 했고, commit lineage와 실제 입력 freshness를 같은 식별자로 표현했다.

Repository 전체 또는 검증 command의 완전한 read-set을 자동 열거할 수는 없다. Changed-path gate가 실행하지 않은 surface, nested manifest와 build 설정, bespoke·수동 검증 입력은 canonical work scope와 toolchain key projection 밖에 남는다. 따라서 content address가 같다는 사실을 전체 검증 freshness로 확대하면 안 된다.

## Decision

- Canonical key projection freshness는 `docs/harness/sdd.md`의 versioned marker로 활성화한다. `canonical-key-projection-v1`로 처음 전환하는 first-parent commit은 verifier role, Codex/Claude implement·verify consumer, lifecycle gate와 parity enforcement로 구성된 readiness bundle을 함께 포함한다. Marker-only와 consumer-only 전환은 fail-closed로 거부한다.
- Prefix-free legacy work는 exact-base 계약을 유지한다. Approved Planned snapshot에 canonical opt-in이 있는 digest work만 content-addressed mode를 사용한다.
- Digest work의 `Verification base ref`(`V`)는 검증 명령이 실제 실행된 trusted `develop` snapshot이다. `Approved spec ref <= V <= PR base <= verifier evidence ref <= HEAD` first-parent lower bound와 Approved/V readiness, exact spec/work snapshot, dependency 상태를 만족해야 하며 base가 전진했다는 이유만으로 V를 갱신하지 않는다.
- Freshness 보장은 세 층으로 분리한다. 첫째, changed-path classifier가 선택해 현재 HEAD에서 실행한 surface command, 둘째, declared scope·amendment·dependency·toolchain의 canonical mode/type/OID projection, 셋째, projection 밖 입력과 미실행 surface에 대한 Verifier의 명시적 판단이다.
- `(V, PR base]`의 first-parent commit별 `--no-renames` delta가 effective scope와 겹치면 원인 feature나 최종 tree entry가 같더라도 보수적으로 stale 처리한다. Closure도 merge 전 collision history를 replay하고 own-scope projection을 merge ref에서 재확인한다.
- Canonical renderer는 하나의 physical repository root에서 real index를 사용하지 않고 `HEAD + current nonignored worktree` candidate를 임시 object directory와 임시 index에 만든다. 이 candidate는 final partial commit과 같다는 보장이 아니며 verifier evidence ref와 HEAD의 entry 검사가 최종 권위다.

## Consequences

- 무관한 `develop` 전진 뒤 실제 rebase가 canonical projection을 바꾸지 않으면 commit ID 변화만으로 verifier evidence를 다시 쓰지 않는다.
- Projection 밖 입력, 실행되지 않은 surface와 manual evidence는 자동 freshness 증명이 아니며 Verifier가 영향과 재검증 필요성을 기록해야 한다.
- Post-verification overlap은 의도적으로 보수적이므로 결과가 되돌아왔거나 같은 feature의 sibling 변경이어도 재검증이 필요할 수 있다.
- Renderer 이후 worktree 변경, ignored force-add 또는 selective commit은 candidate와 final tree를 다르게 만들 수 있으며 lifecycle gate가 entry 불일치를 거부한다.
- 첫 digest opt-in spec이 Approved되기 전에는 activation commit 하나를 revert해 disabled state로 복구할 수 있다. 실제 opt-in artifact가 Approved된 뒤에는 marker만 되돌리면 그 artifact가 invalid해지므로 영향 spec의 material reapproval, artifact migration 또는 forward fix를 함께 수행해야 한다.
