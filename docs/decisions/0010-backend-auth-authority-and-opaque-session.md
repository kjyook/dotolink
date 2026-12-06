# ADR 0010: Backend Auth Authority And Opaque Session

## Status

Accepted

## Date

2026-08-18

## Context

PinPop은 Web과 Native에서 같은 사용자 계정으로 로그인하고 세션을 복원·갱신·폐기해야 한다. 이 결정 전까지 저장소에는 durable user account, session 또는 authentication boundary가 없었고 모든 기존 화면은 anonymous로 동작했다.

로그인 authority를 어디에 둘지는 여러 feature에 걸친 구조 결정이다. Web front-end가 provider SDK나 NextAuth로 session을 직접 만들면 authority가 두 곳으로 갈라지고, Native가 provider token을 직접 보관하면 세 번째 authority가 생긴다. Session 표현을 self-contained token으로 두면 발급자와 검증자를 분리할 수 있는 대신 즉시 폐기가 불가능해진다. 두 선택 모두 로그아웃, 회원 탈퇴, 계정 정지와 refresh 재사용 탐지의 의미를 채널마다 다르게 만든다.

또한 Web browser와 Native app은 credential 보관 능력이 다르다. Browser에는 JavaScript가 읽을 수 없는 저장소가 cookie 말고는 없고, Native에는 OS keychain이 있지만 app 복귀 경로가 URL이라 URL에 실릴 수 있는 값의 위험이 다르다. 두 채널의 저장·전달 경계를 결정하지 않으면 각 구현이 서로 다른 절충을 발명하게 된다.

Kakao Sync가 제공하는 current policy proof를 가입·재동의 가속에 사용할 때도 authority 경계는 달라지지 않는다. Proof 조회는 verified provider profile과 local identity/policy 상태를 먼저 판단한 뒤 필요한 callback에서만 수행하는 Backend provider operation이고, client가 provider token이나 raw proof를 받아 판정하는 구조가 아니다. Proof가 없거나 안전하게 사용할 수 없을 때의 local policy fallback은 [ADR 0011](0011-kakao-single-oauth-signup-continuation-and-auto-link.md)이 결정한다.

이 ADR은 Approved feature spec `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`(PP-122)가 승인한 공통 구조 결정을 기록한다. Endpoint, status code, cookie 이름, 수명 값, table/column, wire literal 같은 exact operational contract의 source of truth는 그 spec이며, 이 문서는 그 값을 복제해 두 번째 권위를 만들지 않는다.

## Decision

### Backend가 유일한 OAuth와 session authority다

- Spring Boot Backend가 authorize URL 생성, OAuth state와 PKCE 발급·검증, provider callback 수신, authorization code 교환, provider 사용자정보 조회, 조건부 Kakao Sync policy proof 조회, PinPop 회원·identity·policy acceptance·session 발급·검증·갱신·폐기를 모두 소유한다.
- Web과 Native client는 authority가 아니라 consumer다. Client는 Backend가 시작한 flow로 진입하고 Backend가 발급한 credential만 보관하며 provider와 직접 통신하지 않는다.
- Client가 보내는 request body나 query의 user ID는 principal 근거가 아니다. 모든 private request의 principal은 Backend가 저장소 상태에서 매번 확인한다.

### Kakao provider token은 callback adapter 안에서만 존재하는 transient 값이다

- Kakao authorization code는 등록된 Backend callback의 inbound query에서만 일시적으로 허용한다.
- Kakao access/refresh token은 provider adapter memory에서 service user ID와 필수 회원정보, 그리고 identity/policy advisory lookup 뒤 eligible한 경우의 current policy proof를 확인하는 동안만 존재하고, 필요한 provider read가 끝나거나 중단되면 callback 종료 전 reference를 폐기한다.
- Provider token을 DB, cache, client response, redirect, retry record, 일반 log와 telemetry에 저장하지 않는다. Provider refresh token flow도 사용하지 않는다.
- Provider adapter는 raw provider response를 application이나 client에 전달하지 않고 verified profile과 bounded proof projection만 반환한다. Provider proof, tag, evidence timestamp와 provider credential은 client-visible auth payload가 아니다.
- 따라서 PinPop session 갱신은 Kakao token이 아니라 PinPop이 발급한 refresh credential로만 수행한다. Backend는 PP-122가 승인한 인증 검증과 unlink adapter 밖의 general-purpose Kakao API proxy 기능을 제공하지 않는다.

### iOS Apple 인증의 제한된 예외

승인된 ios-apple-login spec은 iOS OS 인증에서 받은 code/ID token을 memory-only POST로 Backend에 전달하는 예외를 추가한다. Backend가 발급한 attempt/nonce/verifier 결속, 두 ID token의 서명과 claim 검증을 통과한 뒤 기존 회원·동의·opaque session authority를 사용한다. Apple OS 인증은 별도 browser callback을 만들지 않는다.

Apple refresh token만 서버의 별도 암호화 purpose/keyring으로 identity 또는 짧은 signup continuation에 저장한다. Continuation 완료 시 새 holder AAD로 재암호화하고 취소·만료·terminal에는 지운다. 이 예외는 Kakao token의 transient 계약을 바꾸지 않는다. Token은 client response·URL·일반 로그로 보내지 않으며 `/me`는 DB identity의 provider만 투영한다. W1 서버 source는 W2의 철회 readiness가 연결되기 전 신규 Apple admission을 거부한다.

### iOS 카카오톡 SDK 인증의 제한된 예외

승인된 native-ios-kakaotalk-login spec은 공식 iOS SDK가 카카오톡 인가 코드 교환을 수행하고 callback의 access token 하나를 현재 시도의 메모리에서 HTTPS Backend complete로 제출하는 예외를 추가한다. 기본 SDK 저장 대신 저장하지 않는 TokenManagable을 주입하며 refresh/ID token은 bridge 밖으로 보내거나 저장·갱신하지 않는다. 이 경로는 API HTTPS·전용 Native key·카카오톡 가용성·기존 Auth/Kakao/Native readiness에 따른 서버 capability를 모두 충족해야 한다.

Backend가 발급한 실제 Kakao/NATIVE attempt와 verifier challenge를 원자 claim한 뒤 token-info의 기존 expected app ID·subject·expiry와 /me의 동일 subject·필수 profile을 검증한다. 브라우저 callback과 SDK proof 중 먼저 claim한 경로 하나만 완료한다. 두 경로는 동일 subject lock·정지/탈퇴 fence·Sync proof/local 동의 fallback·기존 verifier-bound ticket 처리를 공유하며 회원·약관·PinPop session authority는 Backend에 남는다. SDK access token은 서버에서도 transient하고 DB·URL·로그·응답에 보존하지 않는다.

기존 Web/Android/browser와 Apple 계약은 그대로다. 전용 SDK 운영 플래그는 추가하지 않는다. 새 API를 서버에 먼저 배포하며 구버전 앱은 기존 endpoint를 유지한다. 기존 서버 readiness 미충족·구 서버의 capability404·Native key 부재는 기존 browser 경로를 유지하고 기존 세션을 폐기하지 않는다. SDK 경로의 실제 계정 인증·Console·key 연결·배포는 source 승인에 포함하지 않는다.

### Android Play 카카오톡 SDK 인증의 제한된 예외

승인된 native-android-kakaotalk-login spec은 위 검증을 운영 `https://dotolink.example`의 공식 Android 앱 `com.sm17.dotolink`에 확장한다. SDK 전용 환경설정은 초기화부터 호스트 환경설정과 격리하며 SDK 최초 인증 전 토큰 저장·갱신을 하지 않는 매니저를 설치한다. SDK 액세스 토큰만 기존 시도의 verifier와 함께 동일한 HTTPS complete로 한 번 제출한다. 실제 카카오톡 복귀는 SDK 전용 Activity가 소유하고 기존 브라우저의 검증된 HTTPS 복귀는 보존한다. Android 시연·개발, iOS, Web과 기존 서버 계정·동의·세션 권위는 유지한다.

### Session credential은 즉시 폐기 가능한 opaque 값이다

- PinPop access/refresh credential과 채널 handoff ticket은 CSPRNG가 만든 256-bit random value에 type/version prefix를 붙인 opaque 문자열이다. 값 자체에 user claim이나 만료 정보를 담지 않는다.
- Server는 raw credential을 저장하지 않고 keyed digest와 key ID만 장기 보관하며 lookup은 constant-time compare를 사용한다.
- 모든 principal resolution은 저장소에서 account 상태, session 상태, 만료와 탈퇴 tombstone을 매번 확인한다. 따라서 logout, 세션 폐기, 계정 정지와 회원 탈퇴가 다음 요청부터 즉시 적용된다.
- 로그인 하나가 독립 session family 하나를 만든다. Refresh는 rotation이며 재사용이 탐지되면 해당 family만 폐기해 blast radius를 한 로그인으로 제한한다.
- Access 수명, refresh idle 수명, session absolute 수명, rotation retry window 같은 exact 값은 PP-122 spec이 소유한다.

### 채널별 credential custody 경계

- Web은 JavaScript가 읽을 수 없는 host-only HttpOnly cookie로 access와 refresh를 보관하고, browser에 보이는 origin의 relative API 경로만 사용한다. Credential은 Backend의 `Set-Cookie`로만 설정·삭제하며 client script가 삭제 성공을 가정하지 않는다.
- Web response body에는 token을 넣지 않는다. Unsafe method는 session에 묶인 CSRF 검사를 별도로 수행한다.
- Native는 access를 process memory에만 두고 refresh를 OS secure storage에 둔다. React state persistence, 일반 파일, 로그와 debug 출력에는 두지 않는다.
- Native의 app 복귀는 설정된 HTTPS link 또는 아래 로컬 예외의 고정 앱 scheme fragment로 전달하는 one-time, short-lived, verifier-bound handoff ticket만 사용한다. Provider code/token, provider subject/profile과 PinPop access/refresh credential은 link에 넣지 않는다.
- Handoff verifier는 OS browser를 열기 전에 durable하게 기록하고, 기록에 실패하면 browser를 열지 않는다. 따라서 app이 종료됐다 복귀해도 같은 verifier로만 handoff를 완성할 수 있다.
- Cross-origin Web credential flow는 사용하지 않는다. Web은 항상 same-origin이고 credentialed CORS는 비활성이다.

### 주소로 선택하는 iOS Simulator 로컬 연결

- Approved `native-local-kakao-login-e2e`이 Native API의 정확한 loopback HTTP와 `pinpop-dev://auth/kakao/callback` 복귀를 추가한다. 새 운영/개발 mode flag나 DB 변경은 없다.
- Backend와 Native는 optional full callback URI를 우선하고, 미설정·빈 값이면 기존 link origin과 path를 조합한다. 두 값이 있으면 각각 검증한 전체 URI가 일치해야 한다. API가 시작 시 선택한 callback은 진행 중 인증 동안 고정하며 같은 DB에서 callback 변경·서버 혼용을 지원하지 않는다.
- 고정 scheme은 iOS `__DEV__`에서만 AuthSession 성공 URL과 cold/warm link를 기존 handoff 처리에 연결한다. 기존 verifier, ticket 일회성·만료, SecureStore write-before-confirm과 중복·취소 소유권을 유지한다. HTTPS browser와 Release signing/association 검증은 유지하며 Android에는 개발 scheme을 등록하지 않는다.
- Provider는 계속 HTTPS로 통신하고 OAuth/session authority는 Backend에 남는다. 실제 계정 테스트와 플랫폼 복귀 실행은 source 검증의 완료 주장에 포함하지 않는다.

### 명시적 iOS 로컬 시연 Release 예외

- `native-async-extraction-push`의 2026-09-18 통합 재승인 R23–R25 범위는 `PINPOP_NATIVE_BUILD_TARGET=ios-local-demo`와 public runtime marker를 함께 지정한 iOS non-debug embedded bundle에서만 같은 고정 callback을 허용한다. 일반 Release의 HTTPS/association 검증과 일반 Debug의 동작은 바뀌지 않는다.
- 로컬 profile은 normalized HTTPS API/Web, 실제 iOS identity와 중복 origin 일치를 검증한다. Generated build는 Debug·EAS·Archive와 development-bundle override를 거부한다. 이는 로컬 산출물 guard이며 변조된 artifact의 배포를 절대 막는 권한 장치가 아니다.
- OAuth authority, verifier-bound handoff, credential custody, session/refresh 및 provider gate는 그대로다. 로컬 시연 구현의 예외는 2026-09-18 통합 재승인에 편입됐으며, source Work 검증과 운영 실행 승인은 별개다. 실제 배포·provider/APNs 활성화는 Reviewed closure 뒤 별도 승인된 execution record가 소유한다.

### 명시적 Android 로컬 시연 Release 예외

- native-android-local-demo은 Android 제외를 로컬 non-debug Release APK에 한해 전향적으로 대체한다. `PINPOP_NATIVE_BUILD_TARGET=android-local-demo`가 exact callback filter와 닫힌 `extra.pinpopAndroidLocalDemo`를 함께 생성한다. 직접 고정한 `expo-constants@57.0.20`으로 Android·non-Expo-Go·non-debug metadata를 검사하고 일반 Android Debug/Release 및 iOS 계약은 유지한다.
- 이 로컬 APK만 기존 `com.anonymous.xnative`와 local debug signer를 보존한다. Debug certificate는 native/JS debug mode를 허용하지 않는다. 최종 Gradle guard는 Release embedded JS, 동일 generated target, Debug/EAS/AAB/skip/development override 금지를 확인한다. fresh standard prebuild는 callback을 제거하고 marker를 표준 값으로 교체한다.
- Android AuthSession의 callback 없는 복귀는 확정 취소가 아니다. unclaimed verifier를 보존한 기존 재시도/취소 화면을 사용하고 explicit cancel/restart/TTL과 accepted callback의 소유권을 지킨다. custom scheme 자체는 인증 증명이 아니며 Backend authority·PKCE·ticket 일회성·SecureStore write-before-confirm은 동일하다.
- Android 공유는 단일 URL prefill이고 async host는 기존 polling을 사용한다. local target에 iOS identity/extension/APNs를 요구하지 않으며 Android push-on은 거부한다. 실제 로그인·설치·MapTiler 호출 성공은 source 검증과 별도의 실행 근거로 확인한다.

### 배제한 대안

- **JWT 또는 self-contained session token**: 발급자와 검증자를 분리할 수 있고 DB 조회를 줄이지만, 즉시 폐기가 불가능해 logout·계정 정지·회원 탈퇴가 token 만료까지 지연된다. PinPop은 탈퇴와 세션 폐기의 즉시성을 우선해 opaque credential과 server lookup을 선택했다. Session 조회 비용은 감수한다.
- **NextAuth 등 Web front-end session 라이브러리**: Web만 빠르게 구축할 수 있지만 session authority가 Web과 Backend로 갈라지고 Native가 같은 authority를 공유하지 못한다. 두 채널이 하나의 session 의미를 공유하는 것이 더 중요하다고 판단했다.
- **Kakao JavaScript/Native SDK와 client-side provider token**: client 구현이 단순해지지만 provider token이 client 저장소와 URL로 퍼지고 provider 신뢰 경계가 client까지 확장된다. Provider token을 서버 adapter 안에 가두는 편이 유출 표면을 작게 유지한다.
- **Native가 provider token을 보관하고 Backend에 제시**: 세션 발급을 단순화하지만 provider token 수명·폐기·재발급을 client가 관리하게 되어 authority가 다시 갈라진다.
- **Native 복귀 link에 PinPop credential 직접 전달**: handoff 단계를 줄이지만 credential이 URL로 흘러 OS·browser 이력에 남을 수 있다. 대신 one-time verifier-bound ticket을 교환 단계로 두었다.
- **Cross-origin Web cookie API**: API hostname을 분리할 수 있지만 credentialed CORS와 cookie 속성 조합이 복잡해지고 실수 여지가 커진다. Same-origin 경로 뒤에 reverse proxy를 두는 편을 선택했다.

## Consequences

- 로그아웃, 세션 폐기, 계정 정지와 회원 탈퇴가 다음 요청부터 즉시 적용된다. 대신 모든 private request가 저장소 조회를 수행하므로 auth 경로의 DB 의존이 상시화된다. 그 연결·pool·runtime role 경계는 PP-122 spec이 현재 owner이고, [ADR 0006](0006-postgresql-flyway-migration-runtime.md)의 개정은 PP-136이 담당한다.
- Provider 장애의 영향 범위가 로그인 시점으로 제한된다. 이미 로그인한 사용자의 session 갱신은 Kakao와 무관하게 동작한다. Optional policy proof를 얻지 못한 callback은 provider token을 보존하거나 재시도하지 않고 ADR 0011의 local re-consent 또는 signup-continuation fallback으로 닫힌다.
- Web과 Native가 같은 session 의미를 공유하므로 정책 재동의, 계정 상태 변화와 탈퇴가 채널마다 다르게 동작하지 않는다. 대신 두 채널의 credential custody가 다르므로 client action 계약을 채널별로 분리해 정의해야 한다.
- Provider token을 저장하지 않으므로 Kakao API 대행 기능이 필요해지면 token 보관·수명·폐기 설계를 새로 승인해야 한다.
- Opaque credential과 digest-only persistence 때문에 credential 조회는 항상 keyed digest 경로를 거친다. Key rotation과 key 제거 조건이 운영 절차의 일부가 된다.
- 이 결정은 [ADR 0005](0005-backend-layering-and-dependency-rules.md)의 계층 경계를 그대로 따른다. Provider adapter와 cryptographic adapter는 infrastructure, use case와 port는 application, HTTP/security mapping은 api, composition과 transaction mechanism은 bootstrap에 둔다. Provider network call은 DB transaction 안에서 수행하지 않는다.
- 이 ADR은 결정만 기록한다. Actual production enable, Kakao console 설정, secret 주입, 공개 origin과 배포는 PP-122가 분리한 PP-123 execution 경계에 남는다.

## 개인 Android 루트 HTTPS 시연의 전향 예외

native-android-root-env-https-demo는 같은 owner 폰의 기존 `com.anonymous.xnative` local Release에만 `root-env-https-v1` 입력 profile을 추가한다. API/Web/link `https://dotolink.example`과 callback `https://dotolink.example/auth/kakao/native`가 고정되고 v2 metadata·exact manifest path·generated Gradle profile과 runtime이 함께 일치해야 한다. 일반 Release/iOS와 기존 v1 custom scheme의 권위는 유지한다.

새 HTTPS profile은 AuthSession과 기존 Linking/foreground recovery를 사용한다. Vault schema와 인증 상태 기계는 그대로 두고 SecureStore 및 install marker port key만 normalized API origin SHA256 namespace로 분리한다. Legacy vault/marker는 읽기·쓰기·삭제·migration하지 않으며 운영 서버에 새로 로그인한다. Digest/metadata 실패는 닫히고 일반 경로로 돌아가 legacy credential을 전송하지 않는다.

Root env allowlist 투영과 Android Apple/push 비활성·frozen TS config 임시 loader는 후속 실행의 private 환경 준비다. 영구 build wrapper나 loader를 추가하지 않는다. Assetlinks 부재 시 이 한 폰의 지원 링크 사용자 선택을 별도로 승인할 수 있으나 verified association·서버 Android 활성화로 표시하지 않는다. 실제 키 주입·기기 교체·제한된 시작 관측과 foreground 인계는 Reviewed closure 뒤 exact command를 별도 승인·병합한 실행 기록만 수행한다. 원 env·legacy credential·현재 동일 signer APK 복원본을 보존하며 앱 시작을 전체 로그인/지도/worker 성공으로 간주하지 않는다.
