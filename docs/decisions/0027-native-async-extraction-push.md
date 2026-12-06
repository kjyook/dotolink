# ADR 0027: Native async extraction and private notification recovery

Status: Accepted
Date: 2026-09-15

## Context

기존 공유 경로는 containing app을 열어 memory-only URL Preview를 만든 뒤 사용자가 동기 추출을 시작한다. iOS Share Extension 수명 안에서 provider 추출을 끝낼 수 없고, 앱을 열지 않는 접수·나중의 후보 선택·push 유실 복구에는 owner-private durable workflow가 필요하다. Provider 호출은 비용과 외부 side effect를 가지므로 응답을 잃은 실행을 자동 반복해서는 안 되며, APNs payload에 Job ID나 장소 정보를 넣어 권한 경계를 우회해서도 안 된다.

## Decision

- Backend가 인증된 owner에 결속된 durable Job과 최소 결과 projection을 소유한다. Share Extension은 독립 `PinPopShare` grant로 접수와 same-key receipt replay만 수행하며 host Bearer, refresh credential, 결과 또는 저장 API를 사용할 수 없다.
- Job admission은 caller input과 최초 effective binding을 서로 다른 purpose-HMAC으로 고정한다. 동일 owner/request key replay는 parent, grant, device, quota를 다시 평가하기 전에 판정하며 changed operation, parent, URL 또는 device binding은 conflict다. URL·결과·grant replay·device token·push resume locator는 다섯 개의 closed AAD tuple로만 암호화한다.
- Worker가 provider dispatch를 시작하기 전 fenced state를 commit한다. 외부 응답이 불명인 run은 `PROCESSING_OUTCOME_UNKNOWN`으로 끝내고 자동 provider 재실행하지 않는다. Broker redelivery, lease recovery와 process restart는 아직 dispatch되지 않았음이 증명된 work만 계속한다.
- 결과 wire는 source title/tag/allowlisted preview와 검증된 Kakao 후보에 필요한 최소 필드만 포함한다. Raw caption, quote, evidence, provider response와 credential은 Job/result/push에 보관하지 않는다. Result expiry는 접수 후 24시간이며 content-free replay tombstone은 총 48시간을 넘지 않는다.
- Async save proof v3는 owner ID, result ID/revision/digest, immutable source-context snapshot ID/digest, original observation time과 proof expiry를 결속한다. Proof refresh는 observation time을 바꾸지 않는다. Explicit 신규 save만 current rights와 proof를 검증하고, 같은 owner의 이미 commit된 exact v3 frozen request만 purpose-HMAC verifier로 proof/right 검사보다 먼저 recorded response를 재생한다. v1/v2와 legacy-null replay는 기존 verifier-first 의미를 유지한다.
- APNs는 delivery hint다. Payload에는 random 256-bit `resumeId`와 closed processing/ready copy만 두고 Job ID, 장소, 계정 또는 credential을 넣지 않는다. 인증 후 resolver가 current active registration과 locator digest를 확인해 fresh Job을 조회하며, 늦은 processing notification도 READY 또는 retention-withdrawn FAILED 같은 최신 단조 상태로 수렴한다. Push 거절·유실과 무관하게 알림 화면과 server-time anchored polling이 복구 authority다.
- 모든 runtime 경계는 개별 default-off flag를 사용한다. Schema, compatible reader, Worker, Native, admission 순서로 배포하고 rollback은 신규 접수를 닫은 채 기존 Job의 조회·drain·expiry를 유지한다. V11 삭제나 사용자 데이터 reset은 rollback이 아니다.

## Consequences

Share Extension은 React Native, Expo runtime, Metro 또는 containing-app launch 없이 bounded 접수만 수행한다. 사용자에게 push 권한이 없거나 APNs가 실패해도 Job 결과는 알림 화면에서 복구할 수 있다. 실행 큐는 개발 예정 placeholder로 유지한다. 반대로 durable queue, 암호화 keyring, retention authorization, provider composition과 device binding 중 하나라도 준비되지 않으면 관련 runtime은 fail-closed한다.

V11과 Rabbit/APNs 운영, 실제 provider retention 권리, bundle/team/APNs identity와 live enable은 source 구현과 별개의 high-risk 실행이다. 실제 iPhone/APNs/provider/사용자 DB 변경은 Reviewed closure 뒤 승인된 execution record가 있어야 한다.
