import { describe, expect, it } from 'vitest';
import { parseKakaoNativeCapabilities, parseKakaoNativeLoginAttemptRequest, parseKakaoNativeLoginAttemptCreated,
  parseKakaoNativeLoginCompleteRequest, parseKakaoNativeLoginCompleted, parseLoginAttemptCreated,
  parseAuthProblem } from './parse';
import { projectAuthProblemAction } from './actions';
const opaque = 'A'.repeat(43);
const expiresAt = '2026-11-05T00:00:00Z';
describe('bound Kakao native proof contract', () => {
  it('separates capability and attempt from the old browser wire', () => {
    expect(parseKakaoNativeCapabilities({schemaVersion:'1',provider:'kakao',enabled:false}).enabled).toBe(false);
    for (const enabled of ['true', null, 0]) expect(() => parseKakaoNativeCapabilities({schemaVersion:'1',provider:'kakao',enabled})).toThrow();
    const request = {channel:'native',returnTarget:'map',nativeTicketChallenge:opaque};
    expect(parseKakaoNativeLoginAttemptRequest(request)).toEqual(request);
    expect(() => parseKakaoNativeLoginAttemptRequest({...request,channel:'web'})).toThrow();
    const attempt = {schemaVersion:'1',provider:'kakao',state:opaque,authorizationUrl:'https://kauth.kakao.com/oauth/authorize',expiresAt};
    expect(parseKakaoNativeLoginAttemptCreated(attempt)).toEqual(attempt);
    expect(() => parseLoginAttemptCreated(attempt)).toThrow();
    for (const patch of [{state:'bad'}, {provider:'apple'}, {nonce:opaque}])
      expect(() => parseKakaoNativeLoginAttemptCreated({...attempt,...patch})).toThrow();
  });
  it('accepts only bounded proof fields and never profile or refresh tokens', () => {
    const request = {state:opaque,verifier:opaque,accessToken:'synthetic-proof'};
    expect(parseKakaoNativeLoginCompleteRequest(request)).toEqual(request);
    for (const accessToken of ['', 'bad token', 'a\n', '한글', 'a'.repeat(2049)])
      expect(() => parseKakaoNativeLoginCompleteRequest({...request,accessToken})).toThrow();
    for (const patch of [{verifier:'bad'}, {subject:'42'}, {appId:42}, {refreshToken:'secret'}, {idToken:'secret'}])
      expect(() => parseKakaoNativeLoginCompleteRequest({...request,...patch})).toThrow();
  });
  it('keeps membership/signup tickets exclusive and credential-invalid unrelated to session refresh', () => {
    for (const [kind, field, prefix] of [['membership-ticket','ticket','pp_nt_v1.'],['signup-policy-required','signupTicket','pp_sc_v1.']] as const) {
      const response = {schemaVersion:'1',kind,[field]:prefix+opaque,expiresAt,returnTarget:'map'};
      expect(parseKakaoNativeLoginCompleted(response)).toEqual(response);
      expect(() => parseKakaoNativeLoginCompleted({...response,accessToken:'proof'})).toThrow();
    }
    const problem = parseAuthProblem({type:'https://pinpop.example/problems/auth',title:'Authentication request failed',
      status:400,code:'AUTH_KAKAO_CREDENTIAL_INVALID',retryable:false},400);
    for (const channel of ['web','native'] as const) {
      expect(projectAuthProblemAction(problem.code,channel)).toMatchObject({retryable:false,cleanup:'none',next:'none'});
    }
  });
});
