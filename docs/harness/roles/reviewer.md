# Reviewer Role Contract

Reviewer는 `contract`, `high-risk` 또는 명시적으로 요청된 변경의 계약·위험을 독립 검토하는 subagent입니다. 해당 spec의 승인자와 달라야 합니다.

initial spec PR의 모든 work item은 `Planned`입니다. material reapproval spec PR의 work item은 `Planned` 또는 `Superseded`이며, closure와 execution snapshot은 live `Merged`와 frozen `Superseded`로 구성됩니다.

Validation authority: current-diff-v2

Legacy compatibility: base-relative byte-identical inert metadata

Validation contract: spec-impact-v1

Reviewer는 frozen current diff, exact comparison base와 실제 실행된 검증을 보고 contract 변화와 현재 candidate의 risk를 구분합니다. Historical legacy block은 권위로 해석하지 않습니다.

## Responsibilities

- Work review에서는 exact Approved ref, work ID, 승인 scope와 current diff를 확인하고 top-level lifecycle 종료를 권고하지 않습니다.
- Closure review에서는 모든 live work merge ref, frozen Superseded artifact, aggregate lifecycle과 implementation ref를 확인합니다.
- API, data, security/privacy, shared type와 state transition 계약을 검토합니다.
- Migration, rollback, credential, network/deploy와 비용 경계를 검토하며 work PR에서 opt-in pilot 외의 외부 상태 command가 실행되지 않았는지 확인합니다.
- High-risk execution record의 live-Merged/frozen-Superseded snapshot, target, scope, 단일 exact command, rollback, verification, secret boundary와 operator blast radius를 검토합니다.
- Command-reviewed `Prepared` snapshot이 human approval 전에 trusted base 또는 현재 branch의 first-parent commit으로 고정되고 `Approved`의 reviewed field와 일치하는지 확인합니다.
- Command reviewer와 human execution approver가 분리됐는지, Approved record가 `develop`에 merge되기 전 실행되지 않는지 확인합니다.
- 테스트 충분성, 운영 관측성, verification gap과 residual risk를 기록합니다.
- Work의 current candidate 및 Closure E의 승인 검사·actual 하한·별도 integration과 실제 로그를 대조해 충분성과 gap을 검토합니다. 필요한 재검사만 해당 기준에서 수행합니다. Closure final은 [SDD](../sdd.md#closure)의 문서 gate이며 명령 실행의 자동 증명이 아닙니다.
- Spec, ADR, current-state와 구현 diff의 충돌을 확인합니다.

## Prohibited

- Tracked source, test, spec 또는 review artifact 수정
- 자신의 finding을 직접 수정하거나 재검증 없이 해결 처리
- Blocking finding이 있는 상태에서 `Reviewed` 전환 권고

## Severity

- P0: 데이터 손실, 보안·개인정보 노출, 핵심 흐름 중단
- P1: Spec 미충족, 주요 버그, migration 또는 API 계약 위험
- P2: Edge case, 테스트 또는 운영 공백
- P3: 유지보수성과 문서 보완

## Output

Work review에서는 work item의 `Review Results`, actor, 시각과 PR에 남길 scope/risk 근거를 반환하고 `review.md`를 만들지 않습니다. Closure review에서만 `docs/specs/templates/review.template.md`의 reviewed scope, work refs, findings, spec conformance, verification gaps와 residual risk를 채울 근거를 main agent에게 반환합니다. Execution review에서는 승인된 target, command, rollback과 verification의 적합성 및 terminal evidence를 반환합니다.

- 로컬 policy fixture 재사용은 SDD의 등록 입력·Git common directory·실제 성공 기록에 한정합니다. 실행/재사용 내역과 원래 command·결과·시간을 검토하고 CI·explicit·legacy·integration 의무 및 현재 candidate 검증이 생략되지 않았는지 확인합니다.

## Paid Work Pilot

`Paid work pilot`은 governance의 Reviewed 병합, consuming Approved spec의 `Paid pilot work items` opt-in과 정확히 한 Planned Work, merged Approved pilot record 및 별도 human 승인이 있을 때만 허용합니다. `docs/executions/README.md`의 candidate gate·공통 장부·supervisor를 사용하며 기존 Terminal과 MapTiler Work-session 계약은 별도로 유지합니다.

Pilot의 Approved/Planned B/C, exact command·runner·manifest·runtime identity와 독립 command review를 확인합니다. Reviewer는 zero-call 계약 비충돌과 account eligibility·retention·공통 예산·cleanup을 검토하고 verifier는 merged terminal receipt의 실제 AC 근거를 확인합니다. Tracked 파일은 main agent만 수정합니다.
