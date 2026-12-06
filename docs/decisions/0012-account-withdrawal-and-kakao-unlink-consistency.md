# ADR 0012: Account Withdrawal And Kakao Unlink Consistency

## Status

Accepted

## Date

2026-08-18

## Context

회원 탈퇴는 PinPop 저장소와 Kakao 두 시스템의 상태를 함께 바꾼다. 사용자는 PinPop에서 탈퇴할 수 있고, Kakao 쪽에서 앱 연결을 해제해 PinPop에 webhook이 도착할 수도 있다. 두 시스템 사이에 분산 transaction은 없다.

따라서 어느 쪽을 먼저 확정할지 정해야 한다. Provider 호출을 먼저 성공시키고 로컬 삭제를 나중에 하면, provider 호출은 성공했는데 로컬 삭제가 실패한 구간에서 사용자는 이미 연결이 끊긴 계정으로 남는다. 반대로 로컬 삭제를 먼저 확정하면 provider 연결이 잠시 남지만 사용자 입장에서 "탈퇴됨"의 의미는 명확해진다.

동시성 문제도 있다. 탈퇴나 외부 unlink가 진행되는 동안 같은 사용자가 다시 로그인하면, 삭제와 재가입이 뒤섞여 방금 지운 계정이 되살아나거나 방금 만든 계정이 오래된 삭제 요청에 의해 지워질 수 있다. 시각(wall-clock)으로 선후를 판정하면 프로세스 clock 차이와 재시도 때문에 판정이 뒤집힐 수 있다.

마지막으로 provider webhook은 지연 예산이 짧다. Kakao는 짧은 시간 안에 응답을 요구하는데, 그 시간 안에 DB 작업이 항상 끝난다고 보장할 수 없다. DB가 느리거나 잠겨 있을 때 요청을 그냥 버리면 unlink 사실이 유실된다.

Webhook HTTP boundary와 background delivery는 서로 다른 runtime 책임이다. API가 provider request를 인증·파싱한 뒤 DB fast path 또는 durable publish까지 소유하고, Worker가 broker message를 consume해 receipt·ordering·삭제 transaction과 delivery outcome을 소유해야 한다. 이 경계를 고정하지 않으면 API가 listener/ACK까지 떠안거나 Worker가 public webhook semantics를 재구현해 두 경로의 삭제 의미가 갈라질 수 있다.

이 ADR은 Approved feature spec `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`(PP-122)가 승인한 공통 구조 결정을 기록한다. Exact deadline, queue/exchange 이름, TTL, retry 일정, status 값, table/column과 wire literal의 source of truth는 그 spec이며 이 문서는 그 값을 복제하지 않는다. Session authority는 [ADR 0010](0010-backend-auth-authority-and-opaque-session.md), 가입과 provider-link residual은 [ADR 0011](0011-kakao-single-oauth-signup-continuation-and-auto-link.md)에 있다.

## Decision

### 로컬 삭제를 먼저 확정하고 provider unlink는 그 뒤에 재시도한다

- 사용자 탈퇴 요청은 PinPop 저장소의 계정·profile·정책 동의·identity·세션·credential을 먼저 한 transaction에서 hard-delete하고 commit한다.
- Provider unlink 호출은 이 transaction 밖에서 수행한다. Provider 호출 결과가 무엇이든 로컬 계정과 세션을 되살리지 않는다.
- Provider unlink가 아직 완료되지 않은 상태는 사용자에게 "삭제 진행 중"으로 응답하고, provider 완료 뒤에 최종 상태가 된다. 로컬 삭제가 이미 끝났다는 사실은 두 응답 모두에서 동일하다.
- Provider 재시도를 위해 필요한 최소한의 암호화된 subject tombstone만 격리해 남긴다. 이 tombstone은 계정 데이터가 아니라 provider 호출 대상 식별자다.
- Tombstone이 활성인 동안 같은 subject의 로그인은 회원·세션을 만들지 않고 삭제 진행 중으로 거절한다. Provider 완료 또는 최종 종료 뒤에야 새 OAuth와 당시 유효한 약관 동의로 재가입할 수 있으며, 이전 계정 데이터를 복원하거나 연결하지 않는다.
- Provider 재시도는 무한하지 않다. 정해진 일정 안에서만 bounded retry하고, 중간 시점부터 낮은 cardinality의 운영자 escalation을 시작하며, 최종 시점에 tombstone subject 자료를 crypto-erase하고 종료한다. Exact 일정은 PP-122 spec이 소유한다.

### 선후 판정은 subject 단위 lock과 DB가 발급한 단조 순서로 한다

- 탈퇴, provider webhook의 state-changing DB path, 로그인 finalize, 채널 handoff finalize, 가입 완료와 Worker의 new-event 처리처럼 subject 상태를 바꾸는 경로는 같은 subject 파생 키의 advisory lock으로 한 subject의 변경을 직렬화한다. Malformed/missing credential과 이미 완료된 event receipt처럼 mutation 없는 fast-fail/idempotent path는 subject lock을 만들 필요가 없다.
- Subject lock이 필요한 경로의 획득 순서는 subject를 먼저 잡고 그 다음 대상 row를 잡는 방향으로 고정한다. Credential 또는 event row를 잠근 뒤 subject lock을 얻는 역순은 금지하며, child-row-only replay/cleanup은 뒤늦게 subject lock을 추가하지 않는다. 이 순서 고정이 lock cycle을 막는다.
- 삭제 이벤트는 로컬 삭제를 commit하기 전에 DB sequence가 발급한 순서 값과 함께 먼저 기록한다. 순서 기록이 삭제보다 늦게 일어날 수 없다.
- 진행 중이던 로그인·handoff·가입 continuation이 이 순서 값보다 앞서면 stale로 판정해 회원·세션·ticket을 만들지 않고 닫는다.
- 외부 unlink로 생긴 순서 barrier에서는 그 값 이후에 시작한 새 시도가 즉시 진행할 수 있다. 사용자 탈퇴로 생긴 barrier에서는 활성 tombstone 판정이 순서 비교보다 앞서므로, 순서가 더 크더라도 provider 완료 또는 최종 종료 전까지는 재가입이 막힌다.
- 선후 판정에 wall-clock timestamp나 프로세스 clock을 사용하지 않는다. 시각 값은 audit, 보존 기간과 재생 안전성 판정에만 쓴다.
- 이 순서 barrier는 짧은 기간만 유지하고, 만료 뒤 정리는 식별 가능한 자료를 한 번에 제거해 신원 없는 receipt만 남긴다.

### Webhook API publisher와 Worker consumer를 durable Rabbit handoff로 분리한다

- API webhook boundary는 provider authentication, strict envelope parsing, canonical event identity/received-time 생성과 DB fast path 또는 Rabbit publish까지만 소유한다. API는 broker message를 consume하거나 ACK하지 않고 Worker는 public webhook HTTP contract를 노출하지 않는다.
- API의 DB fast path는 짧은 응답 예산 안에서 subject lock을 기다리지 않는 try-lock을 한 번만 사용한다. Lock 경합, dependency failure, timeout 또는 불명확한 결과에서는 같은 DB path를 기다리거나 반복하지 않고 즉시 durable fallback으로 이동한다.
- Fallback은 durable exchange와 quorum queue로 보내는 persistent, mandatory, publisher-confirmed publish다. Confirm과 no-return이 함께 확인된 경우만 durable handoff 성공으로 간주하며 API application retry는 하지 않는다. Exact topology와 retry route는 PP-122 spec이 소유한다.
- DB 경로와 queue 경로 모두 실패하거나 불명확하면 provider protocol 상 성공 응답을 돌려주되 durable handoff 성공으로 기록하지 않고, 신원 자료가 없는 critical 신호와 outage alert를 남긴다. 정상 DB에서의 try-lock 경합 뒤 confirmed queue fallback은 장애가 아니라 정상적인 durable 성공이다.
- Worker consumer는 strict message decode, receipt/replay-age 판정, same-subject lock 아래의 fence·delete·receipt transaction과 delivery outcome을 소유한다. Successful DB commit 또는 이미 완료된 same-event receipt를 확인한 뒤에만 ACK하므로 API direct path와 Worker path의 local deletion 의미가 같다.
- Retryable pre-commit failure는 bounded retry queue chain으로만 이동하고 publish confirmation 뒤 original delivery를 ACK한다. Retry publish 자체가 불명확하면 bounded broker redelivery를 사용하며, 소진되면 자동 재생이 없는 DLQ로 보낸다. DLQ 재생은 operator preflight를 통과한 운영자만 수행한다.
- Queue 메시지에는 provider raw 식별자, 이메일, 이름, 오류 문구와 DB 순서 값을 넣지 않는다. Subject는 lookup key 형태로만 싣는다.

### 같은 이벤트의 중복은 receipt로, 오래된 재생은 나이 검사로 막는다

- PinPop ingress가 이벤트마다 UUID와 canonical 수신 시각을 한 번 만들고, 이 값은 재시도·broker 재전달·운영자 재생의 모든 hop에서 byte 단위로 동일하게 유지된다.
- 저장소의 unique event receipt가 at-least-once 중복을 흡수한다. 이미 처리된 receipt는 subject lock도 계정 변경도 없이 idempotent하게 확인만 하고 종료한다.
- 소비자는 subject 자료를 쓰기 전에 receipt를 먼저 확인하고, receipt가 없을 때만 subject lock을 잡은 뒤 DB 시각으로 이벤트 나이를 판정한다. Canonical 수신 시각이 아직 DB 미래에 있으면 계정·세션·순서 기록 없이 retryable pre-commit outcome으로 bounded chain을 진행하고 실제 마지막 시도까지 미래일 때만 DLQ로 종료한다. Replay retention 경계에 도달했거나 지난 오래된 event는 subject mutation이나 retry publish 없이 ACK한다.
- 이 나이 검사의 경계는 receipt가 삭제될 수 있는 가장 이른 시점보다 늦지 않게 둔다. 따라서 receipt가 정리된 뒤에 도착한 오래된 메시지가 그 사이 재가입한 계정을 다시 삭제할 수 없다.
- 이 나이 검사는 같은 이벤트의 재생 안전성만 보장한다. Provider가 별개 HTTP 요청으로 보낸 전달은 서로 다른 이벤트로 취급되며, 이 dedup 보장 밖이다.
- Provider가 지연 재전송을 보내지 않는다는 점, 또는 재가입 직후의 정상적인 later unlink와 구분 가능하다는 점이 provider 공식 문서나 support 확인으로 증명되지 않으면 unlink ingress와 이에 결합된 production auth를 default-off로 유지한다. Preflight에서 중복을 우연히 관찰하지 못한 사실은 이 증거를 대체하지 않는다.

### 배제한 대안

- **Provider unlink 우선, 로컬 삭제 나중**: provider 상태를 먼저 정리할 수 있지만 provider 성공과 로컬 실패 사이에서 사용자가 연결 끊긴 계정으로 남는다. 사용자에게 더 중요한 것은 PinPop 데이터가 실제로 지워졌는지이므로 로컬 우선을 선택했다.
- **Provider 호출을 DB transaction 안에서 수행**: 한 단위처럼 보이지만 네트워크 지연이 transaction과 connection을 붙잡고 [ADR 0005](0005-backend-layering-and-dependency-rules.md)의 no-network-in-transaction 경계를 깬다.
- **Soft delete 후 배치 정리**: 되돌리기 쉽지만 개인정보가 삭제 요청 뒤에도 남고 "탈퇴"의 의미가 흐려진다. Hard-delete와 최소 tombstone을 선택했다.
- **Wall-clock timestamp로 선후 판정**: 구현이 단순하지만 프로세스 clock 차이와 재시도로 판정이 뒤집혀 삭제된 계정이 되살아나거나 새 계정이 지워질 수 있다. DB sequence의 단조 순서를 선택했다.
- **Webhook에서 blocking lock 대기**: 정확도는 높지만 provider 응답 예산을 넘겨 provider가 실패로 간주한다. Try-lock 후 durable fallback을 선택했다.
- **Webhook을 항상 queue로만 처리**: 경로가 하나여서 단순하지만 정상 상황에서도 broker 가용성에 전면 의존하게 된다. DB fast path를 먼저 두고 queue를 fallback으로 두었다.
- **API가 queue consume과 ACK까지 소유**: 한 process에서 끝낼 수 있지만 public request budget과 background retry lifecycle이 결합되고 API scale-out이 consumer topology를 바꾼다. API publisher와 Worker consumer를 분리했다.
- **Webhook 전용 별도 connection pool**: 지연 격리에 유리하지만 pool이 둘로 늘어 saturation 동작과 운영 관측이 복잡해진다. 공유 pool에 짧은 checkout 상한을 두는 편을 선택했다.
- **DLQ 자동 재생**: 운영 부담이 줄지만 잘못된 메시지가 반복적으로 계정을 삭제할 수 있다. 자동 재생 없이 운영자 판단으로 제한했다.
- **시간 기반 subject dedup 또는 재가입 지연**: provider 지연 재전송을 흡수할 수 있지만 정상적인 later unlink까지 삼키고 재가입 경험을 해친다. 대신 provider delivery semantics 증거를 production enable의 gate로 두었다.

## Consequences

- 사용자에게 탈퇴는 즉시 확정된다. PinPop 계정과 세션은 응답 시점에 이미 삭제되어 있고, provider 연결 해제만 뒤따를 수 있다.
- Provider 연결이 잠시 남을 수 있고, provider가 계속 실패하면 정해진 시점에 재시도를 종료한다. 그 시점 이후에는 PinPop이 provider 연결을 정리할 수단이 없으므로 이 한계를 운영이 인지해야 한다.
- Subject 단위 직렬화와 DB 순서 barrier 덕분에 삭제와 재가입이 뒤섞이지 않는다. 대신 같은 subject의 인증 관련 작업이 한 줄로 처리되므로, 해당 subject에 한해 동시 처리량이 제한된다.
- Webhook 경로가 둘이므로 정상 시 지연이 짧고 DB 경합·장애 시에는 API의 confirmed Rabbit publish 뒤 Worker가 처리를 이어간다. 대신 broker와 Worker readiness가 운영 의존성으로 추가되고 queue·retry·DLQ의 provisioning, permission과 consumer attachment가 배포 준비의 일부가 된다.
- DB와 broker가 동시에 실패하면 provider에는 성공 응답을 주지만 durable handoff는 없다. 이 구간은 alert로 드러나며, 다중 시스템 동시 장애 대응은 이번 범위가 아니라 별도 story/spec 평가 대상이다.
- Event receipt와 나이 검사 때문에 같은 이벤트의 중복 전달과 운영자 재생이 안전해진다. Future canonical event는 process clock을 보안 순서로 신뢰하지 않고 DB 시간이 따라올 때까지 bounded retry하며, stale event는 새 계정을 삭제하지 않는다. 반면 provider가 별개 요청으로 보내는 지연 재전송은 이 보장 밖이므로 그 semantics 증거가 확보되기 전에는 unlink ingress와 production auth가 켜지지 않는다.
- 이 결정은 ADR 0010의 즉시 폐기 가능한 opaque session, ADR 0011의 가입 경계와 provider-link residual 처리, ADR 0005의 계층·transaction 경계, [ADR 0006](0006-postgresql-flyway-migration-runtime.md)의 PostgreSQL/Flyway 책임을 그대로 따른다. 새 runtime, API, data 또는 message 동작을 이 문서에서 발명하지 않는다.
- Metric tag는 닫힌 저-cardinality 집합만 사용하고 이벤트 ID를 tag로 노출하지 않는다. Operator에게 전달하는 unlink disposition evidence는 이와 별개로 이벤트 ID, source, canonical 수신 시각, DB 평가 시각과 저-cardinality disposition으로 제한한다. 두 경로 모두 raw provider subject, 이메일, 이름, user/session ID를 넣지 않는다.
- 실제 broker provisioning, provider console 등록, 운영자 재생과 production enable은 PP-122가 분리한 PP-123 execution 경계에 남는다.


## Apple 탈퇴·grant 확인 확장

승인된 `ios-apple-login` W2는 같은 local-delete-first 원칙을 Apple에 적용한다. Kakao의 기존 subject tombstone·webhook/Rabbit 계약은 유지한다.

- Apple은 subject lock/identity 재확인 transaction에서 identity의 `APPLE_PROVIDER_TOKEN`을 `apple-refresh-token-v1 / apple / auth_withdrawal_tombstones / tombstone UUID`로 재암호화한다. Fence·임시 상태 종료·계정 hard-delete와 함께 commit하며 tombstone의 raw subject triple은 항상 null이다.
- Token 부재/복호화 실패에도 로컬 삭제를 commit한다. 이 transaction에서 provider·lookup·token 없는 terminal 기록을 만들며 terminal200 `deleted-provider-action-required`를 반환한다. 그 밖의 사후 실패는202, 철회 완료는204다.
- Commit 뒤 고정 `/auth/revoke`에 refresh token hint로 한 번 요청한다.3초/16KiB/redirect 금지/자동 retry0이고 HTTP200만 완료다. 기존 DB-time day0/1/3/7/14 일정·60초 claim token·7일 escalation을 재사용한다.30일 이후 새 호출을 시작하지 않으며 완료/최종 종료에는 lookup·token·claim을 지운다. 정상30초 sweep과 복구 전 정리는 실행 중인 claim도30일 token 보관 상한에 맞춰 정리한다.
- Apple 신규 로그인 flag를 꺼도 기존 token reader/keyring/signing과 탈퇴·Worker 재시도는 유지한다. 추가 schema 없이 W1 V22를 사용한다.
- Grant 확인은 기존 세션 refresh에서24시간 간격으로만 수행한다. 유효한 로컬 credential을 검증한 뒤 subject-first transaction에서 호출 시각과 generation을 선점하고 provider 호출은 transaction 밖에서 수행한다. 응답 ID token은 signature/issuer/audience/subject/time을 확인하되 과거 로그인 nonce는 요구하지 않는다.
- 새 refresh token이 다를 때만 현재 generation CAS로 token과 generation을 교체한다. 확정 invalid_grant도 같은 generation일 때만 token triple/generation/last-check와 전체 세션·미전달 handoff를 폐기한다. 계정·개인 자료는 삭제하지 않는다. 일시 오류는 로컬 refresh를 유지하고 last-check를 되돌리지 않는다. S2S event 처리·정기 대사·외부 철회에 의한 자동 회원 삭제는 추가하지 않는다.
