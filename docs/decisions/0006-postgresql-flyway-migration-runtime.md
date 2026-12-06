# ADR 0006: PostgreSQL And Flyway Migration Runtime

## Status

Accepted

## Date

2026-08-15

## Context

PinPop repository에는 PostgreSQL에 영속화하는 Backend application code와 production database infrastructure가 아직 없다. `infra/postgresql/`에는 Flyway configuration과 빈 `pinpop` schema를 만드는 V1 migration foundation이 있지만, 개발자가 API·Worker·RabbitMQ와 함께 사용할 local PostgreSQL runtime은 없다. 개발자는 repository root에서 한 명령으로 local stack을 시작하고, application process가 시작되기 전에 Flyway migration이 성공했는지 확인하며, ordinary shutdown 뒤에도 PostgreSQL과 RabbitMQ data를 보존할 수 있어야 한다.

이 환경은 trusted developer workstation과 ephemeral CI runner만을 대상으로 한다. Production deployment, hostile same-user process, remote Docker context, multiple checkout concurrency와 daemon-global image isolation까지 해결하는 operator wrapper는 local development 목적에 비해 복잡하다. 이전 ADR 0006의 sterile wrapper, descriptor sealing, Docker socket binding, OCI/native-platform proof, custom deadline supervisor와 forensic cleanup 계약은 이 위협 모델에 맞지 않으므로 이 revision이 대체한다.

Local foundation은 application persistence를 선점하지 않는다. [ADR 0005](0005-backend-layering-and-dependency-rules.md)의 domain-owned persistence adapter와 bootstrap-owned transaction mechanism 경계를 유지하며, Backend는 이 결정만으로 JDBC, JPA, repository 또는 PostgreSQL runtime query를 갖지 않는다.

이 revision 시점에는 Approved feature spec `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`(PP-122)가 최초 durable auth aggregate와 API·Worker의 첫 PostgreSQL runtime connection을 함께 소유한다. 따라서 이전 revision이 무기한으로 남겨 둔 application DB-free consequence를 그 spec이 승인한 target handoff로 개정하고, local credential interface, service graph, migration/runtime role 분리와 선택·금지 stack도 같은 승인 범위의 목표 값으로 고정한다. 이 문서는 decision record이므로 target 계약만 기록하고 tracked source 적용은 PP-122의 해당 work item이 소유한다.

## Decision

### Database와 migration policy

- PinPop의 relational DBMS는 PostgreSQL이고 schema migration engine은 Flyway다.
- Local/CI service image declaration은 exact `postgres:18.4-trixie`, `flyway/flyway:13.0.0`과 existing `rabbitmq:4.1.4-management`를 사용한다. `latest`는 사용하지 않는다.
- Flyway migration은 application boot가 아닌 separate `migrate` one-shot service가 소유한다. Healthy PostgreSQL 뒤 migration이 성공해야 API와 Worker를 시작할 수 있고, Worker는 healthy RabbitMQ도 기다린다.
- Migration은 immutable forward-only file이다. Applied migration 수정, `clean`, `undo`, automatic baseline, out-of-order execution과 implicit destructive reset을 허용하지 않는다. 실패 또는 변경은 새 versioned corrective migration으로 처리한다.
- `correct-rds-pgtrgm-extension-ownership`의 한정된 예외로, 원본 V8을 byte/checksum 불변으로 유지하면서 V8 미적용 지정 AWS RDS에만 별도 frozen V8 variant를 최초 적용한다. 두 chain은 각자 실제 Flyway checksum을 기록하고 이후 같은 chain을 유지한다. 원본 V8이 이미 적용된 DB에 RDS variant를 사용하거나 그 반대의 혼용은 checksum 검증 실패로 중단한다. `repair` 또는 checksum 무시로 두 이력을 합치지 않는다. 이 예외는 일반적인 migration version 재사용 허가가 아니다.
- V1은 configured database에 빈 `pinpop` schema와 Flyway history만 만든다. Business table, view, sequence, function, extension, role와 seed data는 후속 feature spec 전에는 만들지 않는다.

### Standalone local Compose interface

- Local stack은 deployment `docker-compose.yml`의 overlay가 아닌 self-contained `docker-compose.dev.yml`이다. Top-level project name은 `pinpop-local-dev`이고 exact service set은 `postgres`, `migrate`, `rabbitmq`, `api`, `worker`, exact volume set은 `postgres-data`, `rabbitmq-data`다.
- `extends`, Compose `include`, deployment Compose와 local Compose를 함께 전달하는 command, Web service와 database/user override key를 두지 않는다.
- PostgreSQL database/user는 exact `pinpop`/`pinpop_migrator`, RabbitMQ user/vhost는 exact `pinpop`/`/pinpop`이다.
- API host interface는 exact `127.0.0.1:${PINPOP_API_HOST_PORT:-8080}:8080`, PostgreSQL host interface는 exact `127.0.0.1:${PINPOP_POSTGRES_HOST_PORT:-5432}:5432`다. `migrate`, `worker`, RabbitMQ AMQP `5672`와 management `15672`는 host port를 publish하지 않는다.
- Graph는 `postgres healthy -> migrate completed successfully -> api/worker`와 `rabbitmq healthy -> worker`다. Migration failure 뒤 API와 Worker는 시작하지 않는다.
- Web은 containerize하지 않고 existing pnpm development workflow를 유지한다.

Repository가 제공하는 exact local interface는 wrapper가 아닌 다음 direct aliases다.

```text
pnpm run dev:compose
pnpm run dev:compose:down
pnpm run dev:compose:reset
```

세 alias의 Compose command는 다음 exact prefix와 selector를 직접 반복한다.

```text
env -u PINPOP_POSTGRES_PASSWORD -u PINPOP_RABBITMQ_PASSWORD -u PINPOP_RABBITMQ_ERLANG_COOKIE -u PINPOP_API_HOST_PORT -u PINPOP_POSTGRES_HOST_PORT docker compose --env-file .env.local --project-name pinpop-local-dev -f docker-compose.dev.yml
```

- `dev:compose`는 selector 뒤 exact `up --build -d --wait --wait-timeout 180`을 실행한다.
- `dev:compose:down`은 selector 뒤 ordinary `down`을 실행한다.
- `dev:compose:reset`만 selector 뒤 destructive `down -v`를 실행한다.
- Repository-owned shell wrapper, function, broader environment scrub, custom timeout runner와 process supervisor를 이 interface 앞에 추가하지 않는다.

이 절의 exact service set, graph와 세 alias는 현재 tracked `docker-compose.dev.yml`과 root manifest의 계약이다. 아래 `PP-122 auth runtime target handoff`의 `provision-auth-runtime` 포함 service set과 graph는 target이며, PP-126 `establish-auth-persistence-and-crypto`가 source에 적용할 때 이 절의 service set과 graph를 대체한다.

### Local credential와 interpolation authority

- Gitignored `.env.local`은 exact credential keys `PINPOP_POSTGRES_PASSWORD`, `PINPOP_RABBITMQ_PASSWORD`, `PINPOP_RABBITMQ_ERLANG_COOKIE`와 optional port keys `PINPOP_API_HOST_PORT`, `PINPOP_POSTGRES_HOST_PORT`만 소유한다.
- 세 real credential은 각각 한 physical line의 exact `KEY='<Compose single-quoted literal>'` 형식이며 parsed value는 nonempty여야 한다. Bare 또는 double-quoted credential, embedded CR/LF/NUL, multiline value와 malformed/unclosed quote는 supported input이 아니다.
- Compose single-quote semantics가 허용 literal을 정의한다. Repository는 credential을 trim, normalize, percent-decode하거나 별도 grammar/custom codec으로 재해석하지 않는다.
- Shell environment가 `--env-file`보다 높은 interpolation precedence를 가지므로 `.env.local`을 소비하는 every local/CI Compose invocation은 exact five caller keys를 위 prefix로 제거한다. 다른 caller environment와 current Docker context는 보존한다.
- PostgreSQL과 Flyway는 같은 `PINPOP_POSTGRES_PASSWORD` value를 사용한다. Credential value는 tracked repository, child CLI argument, retained log와 CI artifact에 기록하지 않는다. Local container/daemon inspect visibility와 invocation 중 `.env.local` 변경은 supported security boundary가 아니다.
- New tracked `.env.local.example`은 exact 다음 다섯 줄만 제공한다.

```dotenv
PINPOP_POSTGRES_PASSWORD=''
PINPOP_RABBITMQ_PASSWORD=''
PINPOP_RABBITMQ_ERLANG_COOKIE=''
PINPOP_API_HOST_PORT=8080
PINPOP_POSTGRES_HOST_PORT=5432
```

- Existing deployment `.env.example`은 local template와 별개이며 byte/interface-unchanged로 보존한다.

이 절의 exact five caller keys와 다섯 줄 `.env.local.example`은 현재 tracked 계약이다. 아래 target handoff의 six-key contract와 여섯 줄 example은 PP-126이 source에 적용할 때 이 절의 key 집합과 example을 대체하며, 그전까지 local/CI Compose invocation은 계속 five-key scrub을 사용한다. 이 문서의 나머지 five-key 서술, 곧 `Verification와 bounded CI ownership`의 CI scrub 문장과 Consequences의 five-key 항목도 같은 현재 계약을 가리키며 PP-126 적용 뒤에는 six-key로 읽는다.

### Persistent data와 credential recovery

- `postgres-data`와 `rabbitmq-data` named volume은 ordinary `dev:compose:down`에서 보존한다.
- `dev:compose:reset`은 두 named volume data를 함께 삭제하는 명시적 destructive operation이다. 삭제된 local data는 자동 복구하지 않는다.
- Initialized PostgreSQL password 또는 RabbitMQ password/cookie와 현재 `.env.local`이 달라지면 previous value restoration, automatic rotation과 volume 내부 수정을 지원하지 않는다. Supported recovery는 explicit reset 뒤 현재 `.env.local`로 `dev:compose`를 다시 실행해 두 service를 재초기화하는 것뿐이다.
- Host path 추론 삭제, image prune와 shared tag cleanup은 하지 않는다.

### Verification와 bounded CI ownership

- Work와 closure의 stateful evidence는 fixed developer project, developer `.env.local` 또는 developer volumes를 실행·조회·reset하지 않는다.
- CI는 ephemeral runner에서 unique `pinpop-local-ci-<run-id>-<attempt>` project, repository-external temporary `.env.local`과 disposable named volumes만 사용한다.
- CI temporary credential도 exact single-quoted one-line, nonempty format을 사용한다. File을 소비하는 every CI Compose invocation은 local interface와 같은 exact five-key `env -u` prefix를 직접 사용한다.
- PostgreSQL local workflow job은 exact `timeout-minutes: 30`, stateful smoke step은 exact `timeout-minutes: 20`, `if: always()` cleanup step은 exact `timeout-minutes: 3`이고 Compose startup은 `--wait-timeout 180`을 사용한다.
- CI는 standalone render, fresh migrate, repeated no-op migrate, explicit validate, Flyway history, empty business-object count, health/dependency ordering, ordinary down/up persistence와 exact-project reset 뒤 new-credential initialization을 검증한다.
- Cleanup은 exact ephemeral CI project에 best-effort `down -v --remove-orphans`를 실행한다. Job timeout 뒤 persistent external resource residue-zero를 주장하지 않으며 ephemeral runner 종료를 최종 격리 경계로 사용한다.
- 별도 `timeout`/`gtimeout`, per-phase/per-leaf deadline helper, bounded runner, supervisor와 forensic evidence system은 도입하지 않는다.

### Trusted local prerequisites와 non-goals

- 신뢰하는 developer account/workstation, developer가 선택한 current Docker context, one checkout이 fixed project를 단독 사용하는 정상 흐름과 invocation 동안 stable한 `.env.local`을 전제로 한다.
- Compose project는 container/network/volume name을 격리하지만 daemon-global image cache와 tag는 격리하지 않는다. Same-daemon deployment Compose coexistence, multi-checkout concurrency와 deployment image/tag identity 보존은 지원하지 않는다.
- Persistent daemon binding/rebind, socket inode/device 검사, check-to-connect TOCTOU, remote-context 오사용과 cross-daemon mutation-zero를 보장하지 않는다.
- Credential file inode/snapshot equality, hostile same-user mutation, Docker inspect에서 local-only credential 은닉, OCI digest/native-platform 증명, deployment/dev 전체 field parity와 authentication forensic matrix는 non-goal이다.
- Existing `docker-compose.yml`과 deployment `.env.example`은 independent deployment inputs이며 PostgreSQL server와 automatic migration을 추가하지 않는다. 이 ADR은 deployment나 actual external environment migration을 승인하지 않는다.

### PP-122 auth runtime target handoff

Approved spec `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`(PP-122)가 아래 target 값을 소유한다. 이 절은 target 계약이고, PP-126 `establish-auth-persistence-and-crypto`가 tracked source에 적용하기 전까지 현재 구현은 위 절들의 five-key credential interface, `provision-auth-runtime` 없는 service graph와 Compose profile 없는 local interface로 남는다. 이 ADR 개정은 decision-only이므로 runtime 동작, local data와 external state를 바꾸지 않는다.

**Migration ownership과 schema namespace**

- Flyway migration은 target에서도 external one-shot `migrate` service가 단독 소유한다. Application-embedded Flyway dependency, boot-time migration과 automatic baseline은 도입하지 않는다.
- Existing V1 뒤 exact `infra/postgresql/sql/V2__create_auth_session_lifecycle.sql` 하나가 first business migration이고 PP-126이 유일한 owner다. 다른 work item은 migration file을 만들거나 수정하지 않는다. Applied migration 수정, version 번호 재사용, `clean`, `undo`와 out-of-order execution 금지는 그대로 유지하며, V2 version이 먼저 점유되면 filename을 임의로 바꾸지 않고 material reapproval한다.
- Tracked Flyway `defaultSchema=public`과 `schemas=public`은 바꾸지 않으므로 migration history는 exact `public.flyway_schema_history`에 남는다. V2가 만드는 business table, sequence와 모든 FK/index/constraint relation reference는 exact `pinpop.<name>`으로 완전 수식해 unqualified business object를 `public`에 만들지 않는다.

**Migrator와 runtime role separation**

- Migration credential `pinpop_migrator`와 application runtime credential `pinpop_auth_runtime`을 분리한다. Runtime role은 database CONNECT, `public`/`pinpop` schema USAGE, `public.flyway_schema_history` SELECT, V2 auth table의 DML과 auth sequence USAGE만 가지며 DDL, Flyway history mutation, schema/temp create, table/sequence ownership과 role membership/admin은 갖지 않는다.
- Runtime schema 선택은 exact database-scoped `ALTER ROLE pinpop_auth_runtime IN DATABASE pinpop SET search_path TO pinpop, public` 하나로 고정한다. Role-global setting, JDBC URL query parameter와 connection-init SQL로 schema를 선택하지 않는다.
- Role 생성·교정, password 설정, search-path와 grant 교정은 tracked secret-free read-only asset을 사용하는 idempotent one-shot `provision-auth-runtime` service가 migration 뒤에 수행한다. Application bootstrap과 runtime fixture는 DDL을 실행하지 않는다.
- Role attribute 전체 목록, exact sequence 이름과 PUBLIC privilege가 이 invariant를 우회하지 못한다는 조건을 포함한 grant 계약의 exact 값은 PP-122 spec이 소유한다.

**Target local credential interface**

- `.env.local`과 이 파일을 소비하는 every local/CI Compose invocation은 existing five caller keys에 exact `PINPOP_AUTH_DB_PASSWORD`를 더한 six-key contract를 사용한다. Interpolation precedence, single-quoted one-line 형식과 `env -u` scrub 방식은 그대로이고 key 집합만 여섯으로 확장한다.
- Auth runtime password는 nonempty이고 `PINPOP_POSTGRES_PASSWORD`의 migrator password와 달라야 한다.
- Target `.env.local.example`은 네 empty single-quoted credential과 두 port default의 exact 여섯 줄이다.

```dotenv
PINPOP_POSTGRES_PASSWORD=''
PINPOP_AUTH_DB_PASSWORD=''
PINPOP_RABBITMQ_PASSWORD=''
PINPOP_RABBITMQ_ERLANG_COOKIE=''
PINPOP_API_HOST_PORT=8080
PINPOP_POSTGRES_HOST_PORT=5432
```

- Existing direct aliases `dev:compose`, `dev:compose:down`, `dev:compose:reset`은 동일하게 유지하되 세 invocation 모두 six caller keys를 unset한다. Credential 값은 계속 tracked repository, child CLI argument, retained log와 CI artifact에 기록하지 않는다.

**Target service set과 graph**

- Target local service set은 `postgres`, `migrate`, `provision-auth-runtime`, `rabbitmq`, `api`, `worker`이고 volume set은 `postgres-data`, `rabbitmq-data`로 유지한다.
- Target graph는 `postgres healthy -> migrate completed successfully -> provision-auth-runtime completed successfully -> api/worker`와 `rabbitmq healthy -> worker`다. Migration 또는 provisioning failure 뒤 API와 Worker는 시작하지 않는다.

**Local plaintext exception과 production prohibition**

- Plaintext DB/RabbitMQ endpoint는 exact tracked Compose profile `local-compose`에서만 허용한다.
- DB 예외는 queryless JDBC URL `jdbc:postgresql://postgres:5432/pinpop`와 username `pinpop_auth_runtime`이 모두 exact 일치할 때만 성립한다. JDBC URL의 schema/TLS query parameter와 `currentSchema` override는 금지하고 runtime schema는 위 database-scoped role setting이 선택한다.
- RabbitMQ 예외는 exact `rabbitmq:5672`, vhost `/pinpop`, user `pinpop`일 때만 성립한다.
- 어느 값이라도 다르면 startup fail-closed다. Profile 밖의 모든 non-loopback DB/RabbitMQ endpoint는 hostname-verifying TLS를 요구하고 TLS는 validated Hikari/driver property로만 구성한다.
- Production과 release에서는 `local-compose` profile과 이 plaintext 예외를 금지하며 production gate가 profile absent를 검증한다.

**선택한 stack과 금지 stack**

- Backend database stack은 exact Spring JDBC starter, 그 transitive HikariCP와 PostgreSQL runtime driver만 사용한다. Persistence adapter는 `JdbcClient`를 사용하고 business transaction은 bootstrap-owned exact one `JdbcTransactionManager`와 same Hikari DataSource를 사용한다.
- JPA/Hibernate, Spring Data JPA·JDBC repository, application-embedded Flyway, H2, R2DBC와 JTA는 dependency, annotation과 production type이 모두 0건이다.
- 이 선택은 ADR 0005 경계를 보존한다. Persistence adapter는 `application.port.out`이 소유한 outbound port의 infrastructure 구현이고, DataSource/`JdbcClient`/transaction manager registration과 scheduler·configuration은 bootstrap이 소유하며 infrastructure는 자기 자신을 등록하지 않는다. Kakao network call과 RabbitMQ publish/ACK는 DB transaction 안에 두지 않는다.

**API와 Worker first-persistence handoff**

- API service는 auth capability가 켜지고 serving 또는 unlink ingress가 on일 때만, Worker service는 auth capability가 켜지고 operations가 on일 때만 DataSource, `JdbcClient`, transaction manager와 auth readiness contributor를 만든다.
- Default와 capability-off context에는 DataSource, Hikari pool, `JdbcClient`, `PlatformTransactionManager`, DB health contributor와 connection attempt가 각각 0건이다.
- 두 service는 `provision-auth-runtime` 완료를 기다리고 Worker는 healthy RabbitMQ도 함께 기다린다. Actuator liveness와 public `/api/v1/health`는 DB와 독립이다.
- Auth readiness는 database/user/schema identity, database-scoped search path, `public.flyway_schema_history`의 exact successful V2 row와 fully-qualified `pinpop.*` auth object existence를 확인한다. Exact 확인 항목, pool 값과 시간 bound는 PP-122 spec이 소유한다.

### Application persistence와 production handoff

- 최초 durable aggregate/table과 Backend connection은 Approved feature spec `kakao-oauth-session-lifecycle`(PP-122)이 소유한다. 그 spec이 affected domain, V2 migration과 runtime role, application port, infrastructure persistence adapter, authentication/ownership, retention과 bootstrap-owned transaction mechanism을 위 target handoff대로 정한다.
- 이 decision-only 개정 시점의 tracked Backend source는 계속 DB-free다. PostgreSQL driver, DataSource, `JdbcClient`, repository, transaction과 runtime role은 PP-122의 dependency·runtime work가 적용할 때 들어오며 그전까지 API와 Worker의 DB query behavior는 바뀌지 않는다.
- Production provider, region, network/TLS, backup/restore, HA, credential source/rotation과 actual migration command는 provider-specific high-risk spec 및 merged Approved execution record가 별도로 소유한다. 이 ADR과 이번 개정은 deployment Compose 변경이나 actual external environment migration을 승인하지 않고 local tracked defaults에 secret을 넣지 않는다.

## Consequences

- 개발자는 gitignored `.env.local`을 준비한 뒤 `pnpm run dev:compose` 한 번으로 PostgreSQL, one-shot Flyway migration, RabbitMQ, API와 Worker를 시작할 수 있다.
- Standalone local file과 direct aliases가 deployment Compose와 결합하지 않으므로 local database 도입이 production database 결정을 선점하지 않는다.
- Ordinary down은 PostgreSQL/RabbitMQ data를 유지하고 reset은 두 data set을 함께 삭제한다. Credential 변경을 자동 복구하지 않는 대신 lifecycle이 단순하고 예측 가능하다.
- Exact five-key caller unset은 recognized interpolation value를 `.env.local`에 귀속하지만, current Docker context, other environment, local daemon과 invocation 중 file stability는 trusted prerequisite로 남는다.
- CI는 unique disposable resources와 workflow-level 30/20/3분 한계 안에서 local workflow를 검증한다. Custom security wrapper와 supervisor를 제거하는 대신 timeout 뒤 daemon residue-zero나 hostile mutation 방어를 주장하지 않는다.
- Application source는 이 개정 시점까지 DB-free다. Business schema, Backend persistence adapter와 transaction은 더 이상 미정이 아니라 PP-122 target handoff로 고정됐고, PP-126이 six-key credential interface, `provision-auth-runtime`, V2 migration과 runtime role을 source에 적용할 때 실제로 도입된다.
- Target과 현재 구현을 한 문서에서 구분하므로 PP-126 적용 전 local interface를 six-key/`provision-auth-runtime`으로 오해하거나, 적용 뒤 five-key 설명을 근거로 사용하는 drift를 막는다. 대신 두 계약이 공존하는 동안 문서가 길어진다.
- Migrator/runtime role 분리와 database-scoped search path 덕분에 application runtime은 DDL 없이 fully-qualified `pinpop.*` auth object만 다루고 Flyway history는 `public`에 남는다. 대신 role/password/search-path/grant 교정을 담당하는 `provision-auth-runtime` one-shot service가 local graph에 추가되고 기동 단계가 하나 늘어난다.
- Local plaintext 예외를 exact `local-compose` profile과 endpoint tuple로 좁히므로 production/release에서 같은 편의를 재사용할 수 없고, profile 밖 non-loopback endpoint는 TLS를 요구한다.
- JDBC/Hikari/`JdbcClient` 선택은 명시적 SQL과 작은 runtime surface를 얻는 대신 ORM mapping/lazy loading 같은 편의를 포기한다.
