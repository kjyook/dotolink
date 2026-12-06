# ADR 0011: Kakao Single OAuth, Signup Continuation And Auto-link

## Status

Accepted

## Date

2026-08-18

## Context

PinPop v1의 로그인 provider는 카카오 하나다. 최초 회원과 기존 회원 모두 같은 진입점을 쓰므로 가입과 로그인을 하나의 OAuth 안에서 구분하고, 이미 저장된 local policy acceptance와 callback에서 확인할 수 있는 Kakao Sync policy proof를 어떤 순서로 사용할지 결정해야 한다.

계정을 무엇으로 식별할지도 이 흐름과 결합된다. 이메일은 provider에서 변경될 수 있고 서로 다른 identity를 자동 병합하는 계정 탈취 경로를 열 수 있으므로 immutable identity와 profile을 분리해야 한다. 최초 회원의 policy acceptance가 확정되기 전에는 영구 회원을 만들 수 없지만, verified provider profile은 policy UI보다 먼저 도착한다. Kakao Sync의 exact current proof가 있으면 이 간극 없이 가입을 완료할 수 있고, proof가 없거나 안전하게 사용할 수 없으면 verified profile을 client에 넘기지 않는 단기 server-side continuation이 필요하다.

Kakao Auto-link가 켜져 있으면 provider token 발급 시점에 provider 쪽 앱 연결이 먼저 생길 수 있다. PinPop이 direct 가입이나 continuation 가입을 완료하지 않아도 provider link가 남으므로 "PinPop 가입 상태"와 "provider 연결 상태"가 항상 일치한다고 가정할 수 없다.

이 ADR은 Approved feature spec `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`(PP-122)가 승인한 공통 구조 결정을 기록한다. Provider wire, proof field, timeout, endpoint, problem, cookie·fragment 형식, table·column과 retention 같은 exact operational contract의 source of truth는 그 spec이다. 닉네임 수집과 legacy 암호화 프로필·temporary handoff 전환의 exact 계약은 successor kakao-login-nickname-profile이 좁게 대체한다. 이 문서는 그 값을 복제해 두 번째 권위를 만들지 않는다. Session authority와 credential custody 결정은 [ADR 0010](0010-backend-auth-authority-and-opaque-session.md)에 있다.

## Decision

### Apple successor의 적용 범위

승인된 iOS Apple 로그인은 아래 Kakao 전용 결정에 두 번째 provider의 좁은 예외를 추가한다. Identity는 `(provider, exact subject)`로 구별하고 이메일/subject 문자열이 같아도 자동 연결하지 않는다. Kakao의 숫자 subject·HMAC/AAD와 필수 이메일/닉네임은 유지한다. Apple subject는 opaque ASCII이며 이름을 수집하지 않고 검증된 이메일은 선택적이다.

Apple 신규 가입은 기존 Native signup continuation과 `PINPOP_DIRECT` 정책 동의로만 완료한다. Existing membership ticket, 동의 재시도, session confirm을 재사용하고 Kakao Sync 증빙을 적용하지 않는다. 공통 handoff admission은 저장된 provider에 따르며 신규 로그인 중지 뒤에도 cancel/cleanup은 유지한다. Apple continuation token은 가입 transaction 안에서 identity로 재암호화 이전하고, 더 늦은 인증/검사가 이미 가진 token을 오래된 continuation이 덮어쓰지 않는다. 취소·만료는 로컬 임시 자료 삭제이며 Apple 연결 해제를 뜻하지 않는다.

### Identity key와 encrypted profile을 분리한다

- OAuth identity lookup key는 exact tuple `(kakao, providerSubject)` 하나다. Provider가 제공한 service user ID만 immutable identity key로 사용한다.
- Provider subject는 plaintext unique key가 아니라 keyed lookup value와 암호화된 값으로 보관한다.
- 이메일과 닉네임은 암호화된 회원 profile로만 저장하며 identity key나 account-linking 근거로 사용하지 않는다. Provider 동의·검증 boolean과 raw provider payload는 profile에 영구 저장하지 않는다.
- 이메일과 닉네임은 provider가 검증한 값만 사용한다. 필수 항목이 없거나 검증 조건을 충족하지 않으면 회원·identity·policy acceptance·session을 부분 생성하지 않고 callback을 terminal failure로 닫는다. 사용자가 값을 직접 입력하는 보완 경로는 제공하지 않는다.
- 수집 범위는 service user ID, 이메일과 닉네임으로 제한한다. 다른 provider profile field는 request, application DTO와 persistence에 추가하지 않는다.

Durable `name_*`와 `EncryptedProfile.name()`은 legacy 이름 또는 fresh 닉네임을 담는 private storage slot이며 `profile-name` 암호화 context를 보존한다. 기존 이름은 다음 성공한 OAuth에서 같은 회원의 닉네임으로 교체하고 일괄 삭제하지 않는다. Fresh temporary handoff는 `profile-nickname-v1`로 구별한다. 이전 이름·corrupt pending handoff는 transaction 안에서 terminal close/erase하고 기존 invalid code를 반환하므로 새 닉네임을 되돌리지 않는다. Consumed response replay는 프로필을 다시 쓰지 않는다.

실제 적용 전에 닉네임 전용 동의항목·이메일 권한, 새 human-approved 고지와 정책 버전·Sync tag 정렬을 확인해야 한다. 이름을 수집한다고 설명하는 기존 게시 고지와 서로 다른 name/nickname writer 버전을 그대로 함께 운영하지 않는다. Source 승인은 외부 설정·고지 게시·배포 승인이 아니다.

### 최초 회원과 기존 회원은 one-OAuth 공통 전반부를 공유한다

- 두 경우 모두 같은 login attempt, 단 한 번의 Kakao redirect, 같은 callback claim, token 교환과 필수 사용자정보 검증 pipeline을 사용한다. Provider picker, 가입 전용 OAuth purpose와 두 번째 OAuth를 만들지 않는다.
- Verified subject를 얻은 뒤 Backend가 provider call 없는 advisory lookup으로 local identity와 policy 상태를 먼저 `SUSPENDED`, `ACTIVE` with current acceptance, `ACTIVE` with stale acceptance, missing identity로 분류한다.
- `SUSPENDED`와 `ACTIVE` current는 Kakao Sync proof 조회를 하지 않는다. `ACTIVE` stale 또는 missing이면서 Sync가 enabled이고 attempt의 policy descriptor가 current server mapping과 일치할 때만 같은 transient provider token으로 current proof를 조회할 수 있다. Exact eligibility, proof projection과 provider failure mapping은 PP-122 spec이 소유한다.
- Optional proof가 없거나 안전하게 사용할 수 없으면 provider call이나 OAuth를 반복하지 않는다. `ACTIVE` stale은 local authenticated re-consent로, missing identity는 기존 signup continuation으로 내려간다. 반면 token·profile의 security 또는 integrity failure는 continuation으로 downgrade하지 않고 terminal이다.
- Advisory lookup과 provider proof는 finalize authority가 아니다. Final subject-keyed transaction이 withdrawal tombstone, unlink fence, attempt ordering, identity/account 상태와 current local policy를 다시 읽고 아래 결정을 원자적으로 확정한다.

### Layered direct/fallback flow를 사용한다

```mermaid
flowchart TD
    A["Web/Native: 카카오로 로그인"] --> B["Backend: one login attempt + Kakao OAuth"]
    B --> C["Callback: token + user/me(email/nickname)"]
    C --> D{"Identity status"}
    D -->|SUSPENDED| X["Account disabled; no member/session"]
    D -->|ACTIVE| E{"Current local policy?"}
    E -->|Yes; terms call 0| L["Web session or Native membership ticket"]
    E -->|No| P{"Eligible Sync terms proof?"}
    P -->|Exact KAUTH| U["Append KAKAO_SYNC acceptance"] --> L
    P -->|No proof/error| R["Restricted session + PinPop re-consent"]
    D -->|Missing| K{"Eligible Sync terms proof?"}
    K -->|Exact KAUTH| N["Atomic user/profile/identity/KAKAO_SYNC acceptance"]
    N --> L
    K -->|No proof/error| F["10-minute signup continuation"]
    F --> G["PinPop terms/privacy consent; no second OAuth"]
    G --> H["Atomic user/profile/identity/PINPOP_DIRECT acceptance/session"]
    H --> L
    L --> M["Requested returnTarget; default /me"]
```

Final locked decision은 다음 표로 total한다. Active withdrawal tombstone은 표의 모든 일반 행보다 먼저 `deletion-pending`으로 닫고 member/session/ticket/continuation mutation을 만들지 않는다. 그다음 attempt ordering이 active unlink fence보다 이전이거나 같으면 stale flow로 닫는다. Tombstone이 없는 post-fence fresh attempt만 일반 행으로 진행하며, provider security·integrity failure는 no-proof 행으로 fallback하지 않는다.

| Final identity / policy state | Local authority and mutation | Web handoff | Native handoff |
| --- | --- | --- | --- |
| Active withdrawal tombstone, regardless of ordinary identity/policy row | Tombstone이 최우선이며 member/session/ticket/continuation creation 0; selected flow를 deletion-pending으로 terminalize | Member cookie 없이 deletion-pending outcome | Membership/signup ticket 없이 deletion-pending outcome |
| No active tombstone + attempt/continuation ordering at or before active unlink fence | Fence가 provider proof보다 우선이며 member/session creation 0; selected stale flow를 account-unavailable로 terminalize | Ambient session은 보존하고 selected login/signup state만 정리 | Ambient installation/session은 보존하고 selected handoff만 정리 |
| `SUSPENDED` | Terminal callback; member/profile/identity/policy/session mutation 0 | Login result만 terminalize하고 member cookie를 만들지 않음 | Membership/signup ticket 없이 terminal outcome |
| `ACTIVE` + current local acceptance | Existing local acceptance가 authority이며 proof read 없이 exactly one channel session으로 진행 | Session cookie | Verifier-bound membership ticket; exchange가 session을 발급 |
| `ACTIVE` + stale local acceptance + exact current `KAUTH` proof | Current acceptance를 `KAKAO_SYNC` source로 append한 뒤 exactly one channel session으로 진행 | Session cookie | Verifier-bound membership ticket; exchange가 session을 발급 |
| `ACTIVE` + stale local acceptance + no proof/safe provider fallback | 기존 acceptance를 철회하지 않고 restricted authenticated re-consent로 진행 | Restricted session cookie와 PinPop re-consent | Restricted membership ticket 뒤 session과 PinPop re-consent |
| Missing identity + exact current `KAUTH` proof | User, encrypted email/nickname profile, identity와 `KAKAO_SYNC` acceptance를 한 transaction에서 생성 | 같은 transaction의 session cookie | 같은 transaction의 membership ticket; 생성된 member는 ticket 미교환·만료와 무관하게 보존 |
| Missing identity + no proof/safe provider fallback | Permanent user/profile/identity/policy/session mutation 없이 server-side signup continuation을 만들고, 제출된 current local consent가 있으면 completion transaction에서 user/profile/identity/`PINPOP_DIRECT` acceptance와 session을 생성 | HttpOnly signup-continuation custody; completion 뒤 session | Original verifier-bound signup ticket custody; completion 뒤 channel session |

모든 session-bearing 성공은 요청한 closed return target으로 이동하고 default target은 `/me`다. Web은 callback commit에서 session을 직접 받고, Native는 existing member와 direct-Sync new member 모두 같은 membership-ticket exchange를 사용한다. Missing-identity fallback의 Web cookie와 Native signup ticket은 session도 principal도 아니다.

### Local policy evidence가 지속 권위다

- Provider proof는 local acceptance를 만들기 위한 server-private input일 뿐 client assertion이나 지속 principal이 아니다. Raw proof, provider token, profile, tag와 evidence timestamp를 client auth payload에 넣지 않는다.
- `KAKAO_SYNC`는 exact current `KAUTH` proof를 final transaction이 승인했을 때만 기록한다. `PINPOP_DIRECT`는 continuation에서 사용자가 current PinPop policy를 명시적으로 제출하고 final transaction이 승인했을 때만 기록한다.
- 두 source 모두 commit된 local policy acceptance로 저장된 뒤에는 Backend의 session·authorization 판단 권위가 된다. Sync flag가 꺼지거나 later proof가 없다는 이유로 이미 저장된 current acceptance를 철회하지 않는다. Policy invalidation은 새 local policy version과 fresh acceptance로만 표현한다.
- Direct 또는 continuation completion transaction은 identity, current policy, tombstone과 fence를 다시 검사한다. Concurrent winner가 같은 identity를 먼저 만들었으면 duplicate member를 만들지 않고 현재 local acceptance와 exactly one channel session으로 수렴한다.

### No-proof 신규 회원은 기존 server-side continuation을 사용한다

- Missing identity의 verified subject와 encrypted email/nickname은 client가 아니라 단기 server-side signup continuation에 둔다. Continuation은 session이나 principal이 아니며 private business API 권한이 없다.
- Web은 JavaScript가 읽을 수 없는 cookie custody를, Native는 최초 OAuth 전에 저장한 같은 handoff verifier에 묶인 signup ticket custody를 사용한다. 다른 channel, verifier 또는 installation으로 옮길 수 없다.
- 사용자가 current policy에 동의하면 provider를 다시 호출하거나 OAuth를 다시 시작하지 않고 completion transaction에서 가입과 session을 확정한다. Policy version이 그 사이 바뀌면 original continuation lifetime을 연장하지 않은 채 current consent를 다시 받는다.
- Transaction failure는 continuation을 retryable 상태로 남기고 partial member/session을 만들지 않는다. Success response가 불명확한 retry는 same channel proof에 묶인 bounded replay만 허용한다.
- Cancel, expiry, tombstone 또는 fence terminalization은 continuation의 temporary subject/profile, credential, verifier와 replay material을 crypto-erase한다.

### Auto-link residual을 명시적인 release gate로 둔다

- v1은 Kakao Auto-link를 유지한다. 사용자가 provider 동의를 마친 뒤 PinPop continuation을 취소·방치하거나 callback 이전에 이탈하면 PinPop 가입은 완료되지 않아도 provider link가 남을 수 있다.
- Continuation cleanup은 PinPop의 temporary 개인정보와 credential만 지우며 provider link를 해제했다고 주장하지 않는다. Signup path는 Admin-key Unlink, withdrawal tombstone 또는 durable unlink event를 만들지 않는다. 실제 unlink 책임은 [ADR 0012](0012-account-withdrawal-and-kakao-unlink-consistency.md)의 withdrawal·webhook 경계에 있다.
- Production Web/Native auth를 enable하기 전에 product/privacy/legal owner가 이 abandoned-provider-link residual을 명시적으로 수용해야 한다. Evidence가 없으면 signup 분기만이 아니라 production Web/Native auth 전체를 default-off로 유지한다. Signup-only flag로 이 residual을 우회하지 않는다.

### Manual signup은 별도 future decision이다

- Auto-link를 끄고 provider의 별도 signup API로 연결을 완료하는 Manual signup은 v1 범위가 아니다.
- Provider link와 PinPop membership의 exact parity가 필수 요구로 확정되면 provider permission/configuration, provider token 임시 보관, remote/local compensation과 새 live preflight를 별도 material high-risk spec으로 승인한다. PP-123 execution에서 임의로 도입하지 않는다.

### 배제한 대안

- **이메일 기반 account linking**: 변경 가능한 profile을 identity로 사용하면 서로 다른 provider identity를 자동 병합하는 계정 탈취 경로가 생긴다. Provider subject만 identity key로 사용한다.
- **모든 신규 회원에게 항상 PinPop policy 화면 표시**: 단순하지만 exact current Kakao Sync proof도 버려 불필요한 가입 단계를 만든다. Exact proof의 direct path와 기존 continuation fallback을 계층화했다.
- **Optional proof failure를 전체 로그인 실패로 처리**: Provider policy endpoint의 일시 장애가 기존 회원 로그인과 신규 가입을 모두 막는다. Verified profile을 보존한 채 stale member는 local re-consent, missing identity는 continuation으로 진행한다.
- **Raw proof 또는 client assertion 신뢰**: Client가 policy proof를 선택·변조하거나 provider credential을 보관하게 된다. Backend adapter의 bounded projection과 final local transaction만 신뢰한다.
- **가입 전용 두 번째 OAuth**: Server continuation이 줄지만 같은 product flow에서 provider 화면을 반복하고 이탈 지점이 늘어난다. One-OAuth와 channel-bound continuation을 선택했다.
- **Policy 전 회원 row 선생성**: 구현이 단순하지만 승인된 local evidence 없이 개인정보와 중단 회원을 영구 저장한다. Exact proof direct commit 또는 local consent completion 전에는 member를 만들지 않는다.
- **Verified profile을 client에 서명해 전달**: Server row가 줄지만 subject/profile이 client와 URL로 이동한다. Server-side encrypted continuation과 opaque credential을 선택했다.
- **사용자 직접 입력 fallback**: Provider가 이메일·이름을 제공하지 않아도 가입할 수 있지만 검증되지 않은 profile이 섞인다. 필수 profile 검증 실패는 terminal로 닫는다.
- **Auto-link 비활성화나 중단 가입 자동 Unlink를 즉시 도입**: Provider-link parity를 얻지만 permission, token custody와 compensation 책임이 가입 path에 추가된다. V1은 residual을 release gate로 드러내고 parity는 별도 spec으로 미룬다.

## Consequences

- 최초 회원과 기존 회원은 동일한 CTA와 one-OAuth 공통 전반부를 사용한다. Existing current와 direct-Sync new member는 별도 PinPop policy 화면 없이 진행하고, stale member no-proof와 missing identity no-proof만 각각 local re-consent와 continuation UI를 사용한다.
- Kakao Sync proof는 가입·재동의를 가속하지만 local acceptance를 대체하는 장기 authority가 아니다. Proof가 unavailable해도 provider retry나 second OAuth 없이 기존 local path로 수렴한다.
- Native direct-Sync 가입은 callback transaction에서 member를 확정하고 membership ticket은 session handoff만 담당한다. Ticket이 교환되지 않거나 만료돼도 이미 생성된 user/profile/identity/policy를 삭제하지 않는다.
- Continuation에 temporary encrypted PII가 생기므로 cancel·expiry·terminal cleanup과 bounded replay가 개인정보 보호와 정확성의 필수 구성요소가 된다. 다른 device, browser 또는 channel로 continuation을 옮길 수 없다.
- 중단된 가입은 PinPop temporary PII를 남기지 않지만 provider link는 남을 수 있다. 이 비대칭의 human acceptance가 없으면 production auth를 enable하지 않는다.
- Identity가 provider subject로 고정되므로 Kakao 이메일 변경은 같은 account를 유지하지만 다른 provider나 다른 Kakao identity를 자동 연결하거나 복구하는 경로는 없다.
- 이 결정은 ADR 0010의 Backend-only authority·opaque credential, [ADR 0005](0005-backend-layering-and-dependency-rules.md)의 layer·transaction 경계와 [ADR 0006](0006-postgresql-flyway-migration-runtime.md)의 PostgreSQL/Flyway 책임을 보존한다. Provider reads는 DB transaction 밖에 있고 final local transition만 transaction에서 확정한다.
- Kakao Console의 Sync/Auto-link 설정, legal mapping, live proof, production enable과 residual acceptance evidence는 PP-122가 분리한 PP-123 execution 경계에 남는다. 이 ADR revision은 runtime source, credential, provider console 또는 external state를 변경하지 않는다.


