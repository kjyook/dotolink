# ADR 0005: Backend Layering And Dependency Rules

## Status

Accepted

## Date

2026-08-01

## Context

PinPop Backend는 package-by-feature 형태를 일부 사용하지만 공통 layer 책임과 의존 규칙은 아직 고정돼 있지 않습니다. URL extraction은 application port를 일부 두고도 `application`이 concrete config와 provider type을 import하고, Spring composition이 `application`, `config`, `provider` package에 나뉘며, HTTP inbound는 `web`, Worker runtime scaffold는 root `worker` package에 있습니다. 따라서 현재 package 이름만으로 public contract, framework-independent core, adapter와 composition root를 구분할 수 없습니다.

지도 provider, OCR, persistence와 queue-backed worker 같은 후속 기능이 각자 다른 구조를 만들기 전에 HTTP와 Worker inbound, application/domain, outbound adapter, Spring registration, failure와 transaction의 장기 경계를 정해야 합니다. 이 결정은 목표 구조를 확정하지만 현재 Java source가 이미 준수한다고 간주하거나 migration과 executable enforcement를 수행하지 않습니다.

## Decision

### 적용 범위와 package layout

Backend production code는 package-by-feature를 사용합니다. 책임이 실제로 있을 때만 아래 package를 만들며 빈 layer package는 만들지 않습니다.

| Package | Responsibility |
| --- | --- |
| `com.pinpop.<feature>.api` | HTTP inbound, HTTP wire type, binding, validation과 response/problem mapping |
| `com.pinpop.<feature>.worker` | Message/listener, scheduler와 background inbound, transport decode와 delivery outcome mapping |
| `com.pinpop.<feature>.application` | Use case, orchestration과 inbound/outbound port |
| `com.pinpop.<feature>.domain` | 선택적 business invariant, entity, value object, policy와 domain failure |
| `com.pinpop.<feature>.infrastructure` | Persistence, provider, outbound messaging와 clock adapter 및 vendor wire/error mapping |
| `com.pinpop.<feature>.bootstrap` | Bean 구성과 선택, condition/profile, configuration properties, executor, transaction과 delivery mechanism |

`com.pinpop.PinpopBackendApplication`은 전역 Spring process entrypoint로 허용하는 유일한 root-package 예외입니다. Generic `common`/`shared` dumping ground나 shared kernel은 별도 Approved spec 또는 Accepted ADR 없이 도입하지 않습니다.

ADR 0005가 Accepted된 뒤 새로 추가하거나 실질적으로 변경하는 Backend code는 이 결정을 따라야 합니다. 따를 수 없으면 해당 Approved feature spec이 exact deviation, 이유, 영향 layer/port와 제거 또는 공통 규칙으로 표준화할 계획을 기록해야 합니다. 현재 source migration과 enforcement는 후속 Approved refactoring/enforcement spec의 범위입니다.

### Application boundary

허용하는 production application subpackage는 다음 셋뿐입니다.

- `application.port.in..`: inbound interface와 command, result, typed failure를 소유하는 유일한 cross-feature public boundary입니다. Signature는 JDK type과 같은 `application.port.in` prefix의 type만 노출합니다.
- `application.port.out..`: application이 요구하는 outbound capability interface와 request, result, typed failure를 소유합니다. 해당 feature의 application, infrastructure와 bootstrap만 사용합니다.
- `application.service..`: inbound port implementation과 orchestration helper를 소유합니다.

Java `public` modifier가 아니라 exact `application.port.in` package prefix가 다른 feature에 공개되는 contract selector입니다. Production type을 `application` root에 직접 두거나 다른 application subpackage를 추가하려면 Approved deviation이 필요합니다.

`api`와 `worker`가 application use case를 호출할 때는 항상 `application.port.in`을 경유합니다. Application outbound port는 `GeminiClient`, `KakaoMapClient` 같은 vendor 이름이 아니라 application이 요구하는 capability로 명명합니다.

### 동일 feature dependency

동일 feature의 허용 production dependency edge는 다음과 같습니다.

| Caller | Allowed target |
| --- | --- |
| `api..`, `worker..` | `application.port.in..` |
| `application.service..` | `application.port.in..`, `application.port.out..`, own `domain..` |
| `application.port.in..` | JDK, same `application.port.in..` only |
| `application.port.out..` | JDK, same `application.port.out..`, own `domain..` |
| `domain..` | JDK, same `domain..` only |
| `infrastructure..` | `application.port.out..`와 adapter mapping에 필요한 own `domain..` |
| `bootstrap..` | own `api..`, `worker..`, `application..`, `domain..`, `infrastructure..` |

이 표에 없는 edge와 모든 dependency cycle을 금지합니다. 특히 application/domain이 `api`, `worker`, `infrastructure`, `bootstrap` 또는 concrete provider를 import하는 것, `api`/`worker`가 infrastructure를 직접 호출하는 것, infrastructure가 `api`, `worker` 또는 bootstrap을 import하는 것을 금지합니다.

### Cross-feature dependency

허용하는 cross-feature production import는 정확히 두 가지입니다.

1. `caller.application.service.. -> target.application.port.in..`: constructor-injected synchronous use-case 호출
2. `caller.bootstrap.. -> target.application.port.in..`: 그 dependency의 bean wiring

`caller.api`, `caller.worker`, `caller.application.port.in`, `caller.application.port.out`, `caller.domain`, `caller.infrastructure`는 target feature의 어떤 package도 import할 수 없습니다. 허용된 caller도 target의 `application.service`, `application.port.out`, `domain`, `api`, `worker`, `infrastructure`, `bootstrap`을 import할 수 없습니다. 모든 cross-feature cycle을 금지합니다.

Cross-feature event/message와 다른 비동기 호출 contract는 이 결정에 포함하지 않으며 별도 Approved feature spec 또는 Accepted ADR이 필요합니다.

### Type과 mapping ownership

| Type or mapping | Owner |
| --- | --- |
| HTTP request/response DTO, serialization, HTTP validation, principal/context extraction | `api` |
| HTTP wire request -> inbound command, inbound result/failure -> canonical HTTP response/problem | `api` |
| Broker/scheduler wire DTO, header, envelope, decode/schema validation, trigger context | `worker` |
| Worker wire input -> inbound command, inbound result/failure -> delivery outcome | `worker` |
| Inbound interface, command, result, typed failure | `application.port.in` only |
| Outbound interface, request, result, typed failure | `application.port.out` |
| Entity, value object, invariant, policy, domain failure | `domain` |
| Provider/persistence wire DTO, SDK/client와 vendor error mapping | `infrastructure` |

Inbound adapter는 자기 wire type과 `application.port.in` type 사이 mapping만 소유합니다. Application/domain type은 HTTP status, AMQP, Jackson/Spring MVC, JPA 또는 vendor transport detail을 노출하지 않습니다. Provider SDK/client, vendor wire DTO와 provider exception은 infrastructure adapter 내부에 격리합니다.

Infrastructure adapter는 self-registering component가 아닌 plain outbound-port implementation입니다. `bootstrap`이 port마다 production concrete adapter를 정확히 하나 선택합니다. 복수 binding이나 runtime selector는 해당 Approved feature spec이 선택 규칙을 명시할 때만 허용합니다.

### Failure와 Worker delivery

Failure는 inbound 방향으로 각 경계에서 변환합니다.

- Infrastructure는 vendor/library failure를 outbound-port typed failure로 변환합니다.
- Application은 domain/outbound failure를 use-case result 또는 typed failure로 조정합니다.
- API는 inbound result/failure와 예상하지 못한 failure를 canonical sanitized HTTP problem으로 변환합니다.
- Worker는 inbound result/failure와 예상하지 못한 failure를 sanitized delivery outcome으로 변환합니다.

어느 inbound boundary도 raw provider payload, credential 또는 private source data를 노출하지 않습니다.

Worker는 deserialization, schema/header validation, principal/correlation/idempotency input 추출, own inbound-port 호출과 delivery acknowledgment를 소유합니다. Message listener를 도입하는 feature spec은 decode failure, 모든 application outcome과 unexpected failure를 `ACK | NACK_REQUEUE | REJECT_NO_REQUEUE`에 완전 매핑하고 retry bound, idempotency와 DLQ 존재 여부를 정해야 합니다. 성공 ACK는 application unit-of-work commit 뒤에만 가능하며, 명시적인 bounded/idempotent contract 없이 `NACK_REQUEUE`를 사용하지 않습니다. Scheduler/background trigger에는 ACK가 없고 해당 feature spec이 trigger, overlap과 retry policy를 정합니다.

Business retry는 application, provider retry는 infrastructure, listener와 delivery configuration은 bootstrap이 소유합니다.

### Transaction ownership

Business unit of work의 의미와 경계는 application use case가 소유하고 transaction mechanism의 선택, 구성과 적용은 bootstrap이 소유합니다. Transaction이 필요한 inbound use case는 bootstrap-owned decorator 또는 동등한 composition을 통해 `application.port.in` 경계에 transaction을 적용합니다. Annotation 기반, programmatic transaction 또는 proxy 배치 같은 구체적인 방식은 이 ADR이 고정하지 않고 해당 Approved feature spec과 implementation plan이 선택합니다.

API controller, Worker listener와 persistence/provider adapter는 business transaction을 시작하거나 소유하지 않습니다. Worker delivery transaction과 ACK configuration은 bootstrap이 소유하며 business transaction과 구분합니다. DB commit과 broker ACK/provider call의 atomicity, outbox/inbox 또는 exactly-once를 별도 Approved contract 없이 가정하지 않습니다. 외부 network call을 DB transaction 안에 포함하려면 일관성 필요, timeout, failure와 rollback 근거를 해당 feature spec에서 승인받아야 합니다.

### Framework와 registration

Layer responsibility를 보존하는 범위에서만 framework API와 annotation을 사용합니다.

- `api`는 HTTP endpoint, binding, validation과 exception translation에 필요한 transport annotation을 사용할 수 있습니다.
- `worker`는 listener, scheduler와 delivery binding에 필요한 inbound annotation을 사용할 수 있지만 object registration과 delivery configuration은 bootstrap composition을 경유합니다.
- `application`과 `domain`은 framework import, annotation과 framework-managed registration을 갖지 않습니다.
- `infrastructure`는 adapter 구현과 wire mapping에 필요한 framework API와 mapping metadata를 사용할 수 있지만 component stereotype, configuration class 또는 다른 self-registration mechanism으로 production bean을 등록할 수 없습니다.
- `bootstrap`은 configuration properties, profile/condition, framework enablement, Worker, transaction mechanism과 inbound/outbound adapter composition의 유일한 소유자입니다.

HTTP inbound stereotype과 bootstrap configuration 이외의 feature production registration은 bootstrap의 명시적 composition을 경유합니다. Field injection과 추가 broad component scan을 허용하지 않습니다. 새 annotation 또는 registration mechanism이 이 책임 모델에 직접 들어맞지 않으면 해당 Approved feature spec에 exact deviation, 이유, 영향 layer/port와 제거 또는 공통 규칙으로 표준화할 계획을 기록합니다.

Framework-version-specific annotation 목록, 특정 transaction annotation 배치와 executable lint/ArchUnit rule은 이 ADR이 고정하지 않으며 후속 Approved refactoring/enforcement spec이 소유합니다.

### Domain creation

Domain layer는 business invariant, 상태 전이, value semantics, 독립 policy 또는 여러 use case가 공유하는 business behavior가 있을 때만 만듭니다. 단순 transport mapping, CRUD/pass-through orchestration 또는 provider response를 이름만 바꿔 감싸기 위해 빈/anemic domain layer를 만들지 않습니다. Domain이 불필요한 feature는 application model을 사용합니다.

### Test ownership

| Test package | Responsibility |
| --- | --- |
| `domain` | Spring 없는 invariant/value/policy unit test |
| `application` | Fake outbound port를 사용하는 Spring 없는 use-case test |
| `api` | Request/response, validation과 failure mapping HTTP slice/contract test |
| `worker` | Decode, mapping, fake inbound-port와 ACK/failure decision test |
| `infrastructure` | Local stub 또는 승인된 격리 환경의 adapter contract test |
| `bootstrap` | Context/profile, single-adapter selection, listener/ACK와 transaction wiring test |

Live paid provider는 기본 architecture verification에 포함하지 않습니다.

### Migration과 enforcement

이 ADR은 stable architecture 원칙만 기록합니다. 현재 `web`, root `worker`, application/provider configuration과 기존 package dependency를 새 ADR 준수로 재해석하지 않으며 broad suppression이나 baseline으로 현재 위반을 승인하지 않습니다.

후속 Approved refactoring/enforcement spec이 current violation inventory, package migration, wiring, regression plan, framework-version-specific annotation/dependency lint와 ArchUnit 같은 fail-closed executable enforcement를 소유합니다. 이 ADR 자체는 Java source, build dependency, runtime API/data/message behavior 또는 external state를 변경하지 않습니다.

## Consequences

- HTTP와 Worker inbound가 같은 application use case contract를 사용하되 각 transport의 wire와 failure/delivery 의미를 분리합니다.
- Cross-feature public surface가 `application.port.in`으로 제한되어 package 이름과 dependency review 기준이 명확해집니다.
- Framework-independent application/domain과 bootstrap-owned composition으로 business responsibility와 runtime mechanism을 분리합니다.
- Current Backend는 즉시 conformant가 되지 않으며 후속 migration과 executable enforcement가 필요합니다.
- 복수 binding, async cross-feature contract와 transaction/provider 결합은 편의상 추가할 수 없고 별도 승인 근거가 필요합니다.
