# ADR 0014: Saved-place Persistence Runtime And Shared Provider Data

## Status

Accepted

## Date

2026-08-25

## Context

Approved PP-148 saved-place persistence spec은 인증된 사용자가 PP-147의 verified Kakao 장소를 PostgreSQL 카드로 저장하는 첫 auth 외 business persistence를 정의한다. 현재 Backend에는 auth가 소유한 single Hikari DataSource, `JdbcClient`, primary `JdbcTransactionManager`와 application runtime role `pinpop_auth_runtime`이 이미 있다. Saved-place 전용 pool, credential, role 또는 transaction manager를 하나 더 만들면 같은 API process 안에서 connection budget, transaction 경계, readiness와 credential rotation이 갈라진다.

저장 데이터의 소유권도 구분해야 한다. Instagram source, preview, AI annotation과 card state는 사용자 계정에 종속되는 private data다. 반면 owner가 저장을 확정한 Kakao provider ID의 장소명, 주소, 좌표와 Kakao URL은 여러 사용자가 같은 provider place를 저장할 때 동일한 observation을 중복 보관할 필요가 없다. 이 값을 사용자별 snapshot으로만 두면 shared read에서 같은 장소를 사용자마다 별도로 관리해야 하고, 반대로 provider identity row에 current 값을 복사하면 immutable observation과 current pointer가 서로 다른 값을 가질 수 있다.

PP-147 R29는 당시 persistence owner가 없었기 때문에 provider observation을 owner-private card snapshot 밖에 장기 보존하지 못하게 했다. PP-148은 owner가 확인한 selected Kakao projection에 한해서만 그 제한을 명시적으로 대체한다. Instagram source/content type/nullable preview는 계속 private이고, PP-147의 epoch-second 단위와 aggregate sealing-time 의미는 바뀌지 않는다. Shared Kakao row는 provider-independent PinPop canonical place나 여러 provider를 합친 public truth가 아니다.

이 결정은 [ADR 0005](0005-backend-layering-and-dependency-rules.md)의 domain-owned persistence adapter와 bootstrap-owned transaction, [ADR 0006](0006-postgresql-flyway-migration-runtime.md)의 external forward-only Flyway와 migrator/runtime 분리, [ADR 0010](0010-backend-auth-authority-and-opaque-session.md)의 Backend-authoritative owner, [ADR 0012](0012-account-withdrawal-and-kakao-unlink-consistency.md)의 local hard-delete 우선 경계를 그대로 사용한다. 다만 ADR 0006이 최초 auth persistence 시점에 고정한 `pinpop_auth_runtime`의 auth-object-only grant allowlist만 아래 exact seven saved-place relation까지 확장해 대체한다. ADR 0006의 role attribute, database/schema privilege, database-scoped search path, `public.flyway_schema_history` read, migrator ownership과 credential boundary는 바꾸지 않는다. Schema, grant, application source와 external environment 변경은 이 ADR이 아니라 PP-148의 후속 work와 별도 execution record가 수행한다.

## Decision

### 기존 single JDBC runtime을 API saved-place write에 재사용한다

- API process의 saved-place write는 auth runtime이 만든 exact single Hikari DataSource, `JdbcClient`, primary `JdbcTransactionManager`와 legacy-named `pinpop_auth_runtime` credential을 재사용한다.
- Saved-place 전용 DataSource, Hikari pool, JDBC credential, application role, transaction manager, JPA/Hibernate, Spring Data, R2DBC 또는 JTA를 추가하지 않는다.
- Persistence adapter는 saved-place application outbound port의 infrastructure 구현이고, transaction mechanism과 adapter composition은 bootstrap이 소유한다. Controller와 persistence adapter는 business transaction을 시작하지 않는다.
- PP-148 save는 local proof verification 뒤 하나의 synchronous PostgreSQL transaction으로 끝난다. Provider network, broker publish/ACK와 다른 external I/O를 이 transaction에 넣지 않는다.
- `pinpop_auth_runtime`이라는 이름은 최초 auth runtime에서 이어진 legacy name이다. 이름과 credential을 generic application runtime role로 바꾸는 작업은 기존 grant와 deployment binding을 함께 이전하는 별도 high-risk migration, Approved spec과 execution record가 소유한다.

### Saved-place runtime composition과 readiness는 API에만 추가한다

- Saved-place capability가 enabled이고 auth principal, JDBC runtime, successful V3와 PP-147 proof verifier가 준비된 API/no-profile context에서만 saved-place application, persistence와 transaction composition을 만든다.
- Worker와 Worker-auth-operations context에는 saved-place API/application/persistence/transaction bean과 saved-place DB query가 0건이다. Account withdrawal/unlink의 기존 auth runtime은 별도 saved-place participant 없이 FK cascade를 사용한다.
- Capability-off API는 reserved authenticated route의 sanitized unavailable behavior만 유지하고 saved-place application/persistence bean이나 query를 만들지 않는다.
- Existing auth readiness seam에 capability-on일 때만 successful V3, exact seven relations와 required runtime grants를 확인하는 narrow saved-place requirement를 기여한다. Missing/failed V3, relation 또는 grant는 fail-closed다.
- Capability-off auth readiness와 public liveness/health의 기존 의미는 바꾸지 않는다. Saved-place는 두 번째 DB health contributor, DataSource 또는 pool을 만들지 않는다.

### Runtime role은 exact relation/verb allowlist만 가진다

`pinpop_auth_runtime`은 기존 auth DML을 그대로 보존하면서 아래 PP-148 relation에 필요한 runtime privilege만 추가로 받는다.

이 relation extension은 ADR 0006의 runtime-role object allowlist에 대한 좁은 successor decision이다. 아래에 없는 saved-place object 또는 verb를 허용하지 않으며 ADR 0006의 기존 auth privilege를 제거하거나 넓히지 않는다.

| Relation | Runtime privilege |
| --- | --- |
| `pinpop.provider_places` | `SELECT`, `INSERT`, column-level `UPDATE` of `current_snapshot_id, updated_at` only |
| `pinpop.provider_place_snapshots` | `SELECT`, `INSERT` only |
| `pinpop.user_sources` | required `SELECT`, `INSERT` only |
| `pinpop.user_place_cards` | required `SELECT`, `INSERT` and column-level `UPDATE` only for columns actually mutated by the Approved card transaction |
| `pinpop.user_place_card_sources` | required `SELECT`, `INSERT` only |
| `pinpop.saved_place_card_batch_requests` | required `SELECT`, `INSERT` and column-level `UPDATE` only if the Approved SQL decomposition mutates a request column after insertion; no unused update grant |
| `pinpop.saved_place_card_batch_results` | required `SELECT`, `INSERT` only |

- Actual SQL이 한 relation의 column을 update하지 않으면 그 relation에는 `UPDATE`를 grant하지 않는다. SQL decomposition은 durable business mutability를 바꾸지 않는 한 migration/transaction work의 구현 세부사항이다.
- Owner-private child row는 `auth_users` FK cascade로 삭제하고 runtime role에 direct `DELETE`를 주지 않는다. Shared provider identity/snapshot은 계정 삭제 뒤에도 보존하므로 direct `DELETE`를 주지 않는다.
- Snapshot `UPDATE/DELETE`, provider observation-column update, provider `DELETE`, DDL, `TRUNCATE`, `REFERENCES`, `TRIGGER`, `MAINTAIN`, schema/database `CREATE` 또는 `TEMP`, Flyway history mutation, routine/role administration, broad sequence/extra-object privilege와 object ownership을 허용하지 않는다.
- Migrator가 schema object와 grant correction을 소유한다. Application bootstrap과 runtime fixture는 DDL이나 grant mutation을 실행하지 않는다.

### Kakao identity/current pointer와 immutable observation을 분리한다

- `provider_places`는 exact `(provider=KAKAO, provider_place_id)` shared identity, `current_snapshot_id`와 mutation timestamp만 가진다. 장소명, category, 전화, 주소, 좌표, Kakao URL, observed-at, handoff revision 또는 digest를 복사하지 않는다.
- `provider_place_snapshots`는 owner 없는 global append-only observation이다. PP-147이 검증한 selected Kakao relational projection, non-negative epoch-second `providerSnapshotObservedAt`, handoff `snapshotRevision=1`, observation digest와 recorded time을 한 row에 함께 보존한다.
- Current display와 ordering tuple은 항상 `provider_places.current_snapshot_id`가 가리키는 same-provider-place snapshot에서 읽는다. Identity row와 snapshot 양쪽에 current 값을 중복 저장하지 않는다.
- Snapshot reuse는 exact `(provider place, provider observed-at, handoff revision, observation digest)`가 모두 같은 경우뿐이다. 같은 장소값이라도 later observed-at이면 accepted provenance가 다른 immutable snapshot이다.
- Current pointer는 locked provider row에서 incoming/current의 `(provider observed-at, handoff revision, raw observation digest)` whole tuple을 비교해 maximum을 가리킨다. Raw digest tie-break는 PostgreSQL `bytea`와 같은 left-to-right unsigned-octet order를 사용한다. Field별 merge와 stale current regression을 허용하지 않는다.
- Save transaction은 snapshot을 content만으로 합치거나 개수를 제한하거나 update, prune 또는 delete하지 않는다. Retention이 실제 storage evidence로 필요해지면 current와 모든 link-referenced snapshot을 보호하는 별도 provider-data maintenance contract, identity, grant/index와 Approved execution이 소유한다.
- 이 model은 Kakao-scoped shared observation일 뿐 provider-independent `places`, cross-provider merge, canonical event/fact/summary 또는 freshness/availability claim을 만들지 않는다.

### Private owner data는 auth-user cascade로 삭제하고 shared data는 보존한다

- `user_sources`, `user_place_cards`, `user_place_card_sources`, saved-place batch request/result와 source-linked AI annotation/preview는 authenticated `user_id`에 묶인 private data다.
- Instagram normalized source URL, resolved content type와 nullable preview URL/observed-at/retention class는 PP-147 private boundary를 유지하고 다른 owner와 합치지 않는다.
- `auth_users` hard-delete는 owner-private saved-place row만 FK cascade로 삭제한다. Shared `provider_places`, every `provider_place_snapshots`와 current pointer에는 user FK가 없고 마지막 card가 사라진 뒤에도 남는다.
- Existing `AccountWithdrawalService`와 `UnlinkEventService`에 saved-place delete hook이나 provider DELETE를 추가하지 않는다. Save가 owner row를 먼저 보호한 뒤 transaction을 시작하므로 save-first는 shared+private commit 뒤 private cascade로, delete-first는 shared mutation 전 whole rollback으로 수렴한다.
- Shared snapshot을 특정 사용자의 카드가 만들었다는 owner ID, private source/preview/annotation 또는 request-local proof/candidate/context 값을 shared relation에 저장하지 않는다.

### Migration과 rollback은 forward-only external execution 경계를 유지한다

- V3는 seven saved-place relation과 grant/readiness contract를 더하는 additive forward migration이다. Applied V3를 수정·삭제하거나 down, `clean`, `undo`, baseline 또는 out-of-order migration을 사용하지 않는다.
- Schema defect는 V4 이상의 새 corrective migration으로 고친다. Application rollback은 capability off 또는 prior Backend deploy로 수행하고 unused V3 relation은 남긴다.
- Spec/work/closure에서는 disposable local/CI PostgreSQL만 사용한다. Production/shared database migration, runtime role/credential mutation, proof key provisioning, deploy, capability enable과 canary는 Reviewed closure 뒤 exact target/command/rollback을 가진 Approved execution record에서만 수행한다.

### 배제한 대안

- **Saved-place 전용 role/pool/transaction manager**: auth와 장애 격리는 커지지만 connection budget, credential rotation, readiness와 transaction ownership이 이중화된다. 기존 single runtime과 relation-level least privilege를 선택했다.
- **모든 provider observation을 owner-private로 복제**: 계정 삭제는 단순하지만 같은 Kakao 장소를 owner마다 중복 저장하고 shared current를 만들 수 없다. Kakao-only shared observation과 private source/card 경계를 선택했다.
- **Current 장소값을 `provider_places`에도 복사**: read join은 줄지만 pointer와 duplicated values가 서로 달라질 수 있다. Pointer-selected single-copy snapshot을 선택했다.
- **동일 content coalescing 또는 임의 snapshot 개수 제한**: row 수는 줄지만 exact accepted observed-at provenance를 잃고 삭제 보호 조건이 없다. PP-148 save에는 retention을 넣지 않는다.
- **Provider-independent `places` 또는 cross-provider merge**: 장기 canonical model을 일찍 만들 수 있지만 PP-148에는 identity resolution과 merge authority가 없다. Kakao-scoped identity로 제한한다.
- **Auth deletion service가 saved-place rows를 직접 삭제**: 삭제 순서를 application에 결합하고 shared provider data까지 지울 위험이 있다. Private FK cascade와 shared retention을 선택했다.

## Consequences

- Saved-place write가 기존 API JDBC runtime의 connection budget과 transaction manager를 공유하므로 새 runtime 운영 요소는 생기지 않는다. 대신 auth와 saved-place 부하가 같은 pool에 모이므로 readiness, timeout과 low-cardinality 운영 관측으로 capacity를 확인해야 한다.
- Relation/column privilege와 negative grant verification으로 legacy-named role의 범위를 saved-place에 필요한 최소 DML로 제한한다. SQL decomposition이 실제 update를 사용하지 않으면 불필요한 update grant도 생기지 않는다.
- 여러 사용자가 같은 Kakao observation row를 재사용할 수 있고 current display는 pointer-selected whole snapshot 한 곳에서 일관되게 읽는다. Later observation은 history를 늘리므로 실제 storage evidence가 생기면 별도 retention feature가 필요할 수 있다.
- 계정 탈퇴는 private card/source/preview/annotation/idempotency data를 삭제하지만 shared Kakao identity와 observation은 보존한다. Shared data에는 누가 저장했는지 나타내는 owner 정보가 없다.
- PP-147의 private Instagram preview와 epoch-second sealing semantics는 유지되고, successor supersession은 verified selected Kakao projection과 그 observed-at/revision에만 한정된다.
- V3와 runtime grant의 actual external 적용은 이 ADR을 Accepted하거나 application code를 merge하는 것으로 승인되지 않는다. Reviewed closure와 별도 Approved execution record가 필요하다.
