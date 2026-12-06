import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';

import { AuthProvider } from './auth-provider';
import { AuthSurface } from './auth-surface';

const surfaceSource = readFileSync(new URL('./auth-surface.tsx', import.meta.url), 'utf8');
const providerSource = readFileSync(new URL('./auth-provider.tsx', import.meta.url), 'utf8');
const publicEntrySource = readFileSync(new URL('./index.ts', import.meta.url), 'utf8');

describe('Web auth accessible surface', () => {
  it('renders the shared loading spinner during server composition', () => {
    const markup = renderToStaticMarkup(
      <AuthProvider>
        <AuthSurface />
      </AuthProvider>,
    );
    expect(markup).toContain('role="status"');
    expect(markup).toContain('aria-live="polite"');
    expect(markup).toContain('animate-spin');
    expect(markup).toContain('불러오는 중');
    expect(markup).not.toContain('<script');
  });

  it('keeps the exact CTA, unchecked consent and 44px action contract', () => {
    expect(surfaceSource).toContain('카카오로 시작하기');
    expect(surfaceSource).toContain('aria-label="DotoLink"');
    expect(surfaceSource).toContain('bg-[#fee500]');
    expect(surfaceSource).toContain('mt-auto');
    expect(surfaceSource).toContain('max-w-[390px]');
    expect(surfaceSource).toContain('처음이라면 로그인 후 가입을 이어서 진행해요.');
    expect(surfaceSource).toContain('/product-experience/login/cafe.png');
    expect(surfaceSource).toContain('/product-experience/login/restaurant.png');
    expect(surfaceSource).not.toContain('rounded-[2rem] border');
    expect(surfaceSource).not.toContain('shadow-[0_24px_70px');
    expect(surfaceSource).toContain('useState(false)');
    expect(surfaceSource).toContain('min-h-11');
    expect(surfaceSource).toContain('focus-visible:outline-2');
    expect(surfaceSource).toContain('tabIndex={-1}');
    expect(surfaceSource).toContain('role="alert"');
    expect(surfaceSource).toContain('policyLinks(policy, currentOrigin)');
    expect(surfaceSource).toContain('모든 기기에서 로그아웃');
    expect(surfaceSource).toContain('계정 탈퇴');
    expect(
      surfaceSource.match(/max-w-\[390px\] flex-1 flex-col overflow-x-hidden overflow-y-auto/g),
    ).toHaveLength(2);
  });

  it('never places response, credential or callback material in a log sink', () => {
    for (const source of [surfaceSource, providerSource]) {
      expect(source).not.toMatch(/console\.|sendBeacon|sessionStorage/);
      expect(source).not.toMatch(/accessToken|refreshToken|providerSubject|response\.text\(/);
    }
  });

  it('keeps the saved-place transport constructor behind the auth-owned public operation', () => {
    expect(publicEntrySource).not.toContain('AuthenticatedSavedPlaceCardRequester');
    expect(publicEntrySource).not.toContain('createBrowserAuthenticatedSavedPlaceCardRequester');
    expect(publicEntrySource).toContain('AuthenticatedSavedPlaceCardRequestAborted');
    expect(publicEntrySource).toContain('AuthenticatedSavedPlaceCardRequestResult');
    expect(providerSource).toContain('readonly savePlaceCards:');
    expect(providerSource).toContain('privatePrincipalCleanupsRef.current.runAll();');
    expect(providerSource).toContain("setState(terminal('security'));");
  });
});
