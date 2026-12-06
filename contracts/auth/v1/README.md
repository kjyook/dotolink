# Auth v1 Canonical Contract Fixtures

Backend Java, Web과 Native가 같은 JSON을 소비하는 auth v1 wire fixture입니다. Exact operational contract의 source of truth는 `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`이고, 이 디렉터리는 그 계약을 파일로 고정합니다.

## Apple additive contract

[승인된 Apple spec](../../../docs/specs/features/ios-apple-login/spec.md)의 `apple-*` fixture는 Native start/complete 전용이다. Kakao bootstrap/parser는 `kakao`에 계속 고정되고 Apple bootstrap은 별도 strict parser를 사용한다. `/me` provider만 두 값을 허용한다. Apple code/JWS/state/nonce는 합성 fixture이며 이메일·이름·provider refresh token을 공개 응답에 추가하지 않는다. `account-deletion-provider-action-required.json`은 terminal HTTP 200 전용이며 기존 pending 202 parser와 혼용하지 않는다.

## Schema version

Wire `schemaVersion`은 exact `"1"`입니다. 이 디렉터리 이름의 `v1`은 같은 wire version을 뜻하며 두 값은 함께 움직입니다. 호환되지 않는 변경은 `contracts/auth/v2/`와 새 `schemaVersion`으로 분리하고 기존 fixture를 수정하지 않습니다.

`LoginAttemptCreated`, `NativeSessionTokens`와 `AccountDeletionAccepted`에는 `schemaVersion` field가 없습니다. 세 DTO는 spec이 정한 exact field 집합만 가지며 여기에 field를 더하지 않습니다. Request DTO에도 `schemaVersion`이 없습니다.

## Policy link boundary

Policy metadata는 full URL을 전달하지 않고 exact `termsVersion`, `privacyVersion`, `termsPath`, `privacyPath`만 전달합니다. Path는 각각 `/legal/terms/{termsVersion}`, `/legal/privacy/{privacyVersion}`와 byte-equivalent해야 하며 query, fragment, alternate path는 없습니다. Web/Native adapter가 trusted Web public origin과 platform standard URL API로 최종 URL을 조합합니다.

`LoginAttemptCreated.authorizationUrl`은 반대로 Backend가 소유하는 opaque navigation target입니다. Shared parser는 2048-byte 상한과 nonblank string boundary만 고정하며 scheme/host/path/query나 Kakao query order를 다시 구현하지 않습니다. Web/Native adapter가 navigation 직전에 platform standard parser로 trusted Kakao HTTPS envelope를 확인합니다.

## Naming

- Valid fixture는 이 디렉터리 바로 아래에 두고 `<dto-kebab-case>[-<variant>].json`을 사용합니다.
- Fail-closed fixture는 `invalid/` 아래에 두고 `<dto-kebab-case>-<위반내용>.json`을 사용합니다.
- Byte 단위로만 위반인 fixture는 `invalid-raw/` 아래에 같은 규칙으로 둡니다. 아래 절을 반드시 함께 읽으십시오.
- Problem body는 `problem-<code-kebab-case>.json`을 사용합니다.
- Request body는 `<endpoint-kebab-case>-request-<channel>[-<variant>].json`을 사용합니다. Response fixture와 prefix가 겹치므로 parity test의 router는 request prefix를 먼저 검사합니다.
- 파일은 공백 없는 compact JSON 한 줄과 trailing newline으로 저장합니다. Parser 출력의 field 순서와 byte 단위로 일치해야 하므로 재정렬하거나 pretty-print하지 않습니다.

## `invalid-raw/`: byte 단위 위반

`invalid/`와 달리 이 fixture들은 **parse된 객체로는 위반이 아닙니다.** 같은 member 이름을 두 번 담고 있고 마지막 값이 canonical이라, `JSON.parse`나 `Response.json()`을 거치면 정상 fixture와 byte-identical한 객체로 붕괴합니다. 승인 계약은 invalid UTF-8과 duplicate JSON field를 fail-closed로 요구하므로 이 문서들과 같은 byte-level 위반은 raw bytes에서 판정해야 합니다.

**소비자는 반드시 raw bytes를 넣어야 합니다.** 이미 parse된 객체를 넣으면 통과하고, 그 결과를 parity 근거로 삼으면 정반대의 결론을 내리게 됩니다.

- TypeScript: `decodeAuthJson(rawBytes, bodyClass)`가 승인 byte 상한을 먼저 확인하고 fatal UTF-8 decode 뒤 duplicate member를 검사합니다. `Response.text()`, `Response.json()` 또는 객체를 받는 parser는 invalid byte sequence나 duplicate member를 복원할 수 없습니다.
  - `bodyClass`는 어느 승인 상한을 적용할지 고릅니다. `problem-`으로 시작하는 fixture는 `"problem"`, 나머지는 `"success"`입니다. 이 corpus에서는 `problem-duplicate-retryable.json`만 `"problem"`이고 나머지 둘은 `"success"`입니다.
  - 상한이 4배 차이 나므로 problem body에 `"success"`를 넘기면 duplicate 검사는 그대로 통과해 test가 녹색이 되지만, 그 소비자는 problem에 4배 느슨한 상한을 채택한 상태가 됩니다.
- Java: invalid UTF-8을 replacement 없이 거부하고 reader를 duplicate-rejecting 모드로 설정한 뒤 파일 bytes를 그대로 읽어 확인합니다. Jackson은 기본값이 마지막 값 채택이므로 `StreamReadFeature.STRICT_DUPLICATE_DETECTION`이 필요합니다.

구현이 갈리면 한쪽은 첫 값, 다른 쪽은 마지막 값을 취해 같은 bytes를 서로 다르게 해석하면서 양쪽 다 수용합니다. 이 corpus가 막으려는 것이 정확히 그 상황입니다.

## Native-only token boundary

`native-session-tokens.json`은 raw PinPop credential을 담는 유일한 **response** fixture입니다. Web response에는 어떤 token field도 없습니다.

Request도 credential을 담습니다. 승인된 redaction 규칙은 access/refresh token뿐 아니라 ticket과 PKCE material까지 포함하므로, 아래 DTO의 값은 모두 log, trace, metric, analytics와 crash report에 남기지 않습니다.

| DTO                           | Credential              | Fixture                               |
| ----------------------------- | ----------------------- | ------------------------------------- |
| `NativeSessionTokens`         | access·refresh token    | `native-session-tokens.json`          |
| `NativeSignupCompleteRequest` | signup ticket·verifier  | `signup-complete-request-native.json` |
| `NativeSignupCancelRequest`   | signup ticket·verifier  | `signup-cancel-request-native.json`   |
| `NativeRefreshRequest`        | refresh token           | 없음                                  |
| `NativeTicketExchangeRequest` | session ticket·verifier | 없음                                  |

뒤의 둘은 fixture가 없고 단위 테스트만 덮습니다. Backend parity를 맞출 때 fixture를 추가한다면 같은 합성 값 규칙을 따릅니다.

Web에서 credential을 옮기는 유일한 경로는 Backend가 설정하는 `Set-Cookie`이고, 그 값은 JSON에 나타나지 않으므로 이 디렉터리에도 없습니다. 따라서 `authenticated-account*.json`에 token field가 생기면 계약 위반이며 `invalid/account-with-access-token.json`이 그 회귀를 고정합니다.

Fixture의 credential 값은 형식만 만족하는 합성 값입니다. 실제 secret, 실제 Kakao 식별자와 production 값은 어떤 fixture에도 넣지 않습니다.

`NativeLoginAttemptRequest`의 `nativeTicketChallenge`는 client가 쥔 handoff verifier의 해시 commitment라 credential이 아닙니다. 승인 계약상 이 값은 authorize URL의 OAuth `code_challenge`와 별개이며, 둘은 이름·값·entropy·저장 위치를 공유하지 않습니다. 다만 redaction 규칙이 PKCE material을 통째로 열거하므로 log와 telemetry에서는 위 credential과 같이 취급합니다.

## 개인정보 경계

Auth projection은 이메일, 이름, provider subject, user ID와 session ID를 반환하지 않습니다. 저장된 Kakao profile은 server-private account data입니다. `invalid/account-with-profile.json`, `invalid/account-with-identifiers.json`과 `invalid/signup-continuation-with-subject.json`이 이 경계를 fail-closed로 고정합니다.

Kakao Sync direct success도 기존 account/Web callback/Native token wire를 그대로 사용합니다. KAUTH proof, provider policy tag와 agreed-at, acceptance source는 server-private이며 `invalid/account-with-sync-proof.json`이 client DTO 유입을 거부합니다.

## Tombstone과 pre-fence problem

`AUTH_ACCOUNT_DELETION_PENDING` JSON problem은 exact HTTP 409입니다. Callback의 clean `deletion-pending`은 problem body가 아닌 out-of-band outcome으로 유지됩니다. Signup continuation과 Native ticket에서 409 tombstone 또는 503 pre-fence가 오면 호출 endpoint context를 가진 action projection만 selected signup/login handoff를 지우며 ambient session과 Native install state를 보존합니다. Context 없는 generic `AUTH_INTERNAL_RETRYABLE`은 어떤 credential도 지우지 않습니다.

## 소비 방법

- TypeScript: `frontend/packages/shared/src/auth/contract-parity.test.ts`가 valid fixture를 round-trip하고 invalid fixture가 `AuthContractViolation`으로 거부되는지 검사합니다. `invalid-raw/`는 raw bytes로 넣어 거부를 확인하고, 같은 문서가 객체 수준에서는 통과한다는 것까지 함께 단언합니다.
- Java: 후속 Backend work가 같은 파일을 test resource로 읽어 serializer parity를 검증합니다. Fixture를 복사하지 않고 이 경로를 참조합니다. `invalid-raw/`는 위 절의 조건을 지켜 raw bytes로 읽습니다.
