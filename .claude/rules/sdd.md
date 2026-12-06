# PinPop SDD Loader

모든 작업에서 `docs/harness/sdd.md`를 change class, lifecycle, 승인 gate, 역할 분리의 source of truth로 사용합니다.

항상 `docs/rules/product-principles.md`를 읽고, spec-gated 변경에서는 활성 spec과 관련 accepted ADR을 current-state보다 우선합니다.

모든 spec-gated planning은 `docs/rules/domains/README.md`와 affected domain 문서를 읽고 spec에 affected domains, exact references, handoff, deviation과 CBT 영향을 기록합니다. Domain reviewer의 배정이나 별도 Pass는 요구하지 않습니다. Domain Reference는 Proposed planning input이며 Approved spec이나 accepted ADR을 대체하지 않습니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다. 정확히 한 declared live work item의 work PR과 source 없는 aggregate closure PR 순서로 진행하고 Work/closure 단계에서는 관련 `work-items/*.md`도 읽습니다.

`feature`, `contract`, `high-risk` 구현 전 다음 필드를 확인합니다.

- `Status: Approved`
- `Approval: Approved`
- 유효한 `Approved by`
- 유효한 `Approved at`
- 유효한 `Approval reference`

Work PR은 exact Approved `develop` first-parent ref와 `Status: Planned` item을 추가로 확인하고 spec/review를 수정하지 않습니다. Terminal high-risk 외부 실행은 Reviewed closure 뒤 execution record에서 승인합니다. `Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Work evidence는 exact comparison base `V`와 current candidate에 결속합니다. Evidence 뒤 source가 바뀌면 미병합 branch에서 verifier/reviewer transition을 재구성하고, base-Implemented evidence는 unrelated history 때문에 reset하지 않습니다.

Base-existing legacy metadata는 byte-identical inert compatibility로만 보존하며 scope, profile 또는 evidence authority로 사용하지 않습니다.
