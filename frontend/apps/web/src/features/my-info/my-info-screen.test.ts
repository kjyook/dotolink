import { readFileSync } from 'node:fs';

import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';

import { MyInfoLogoutSheet, MyInfoReadyContent } from '../auth/my-info-logout-view';

const screenSource = readFileSync(new URL('./my-info-screen.tsx', import.meta.url), 'utf8');
const viewSource = readFileSync(
  new URL('../auth/my-info-logout-view.tsx', import.meta.url),
  'utf8',
);
const providerSource = readFileSync(new URL('../auth/auth-provider.tsx', import.meta.url), 'utf8');

describe('Figma My Page logout flow', () => {
  it('keeps the ready layout and the separate preserved account-management entry', () => {
    const markup = renderToStaticMarkup(createElement(MyInfoReadyContent));

    expect(markup).toContain('튜토리얼 다시 보기');
    expect(markup).toContain('공유 버튼부터 장소 저장까지,');
    expect(markup).toContain('한 번 더 따라 해보세요.');
    expect(markup).toContain('로그아웃');
    expect(markup).toContain('계정 관리');
    expect(viewSource).toContain('gap-5 rounded-3xl');
    expect(screenSource).toContain("openTutorial('MANUAL_MY_PAGE')");
    expect(screenSource).toContain('onOpenAccount={auth.openAccountManagement}');
    expect(screenSource).not.toContain('AuthSurface');
  });

  it('renders confirm, in-flight, error and session-recovery states without duplicate logout', () => {
    const confirm = renderToStaticMarkup(createElement(MyInfoLogoutSheet, { phase: 'confirm' }));
    const request = renderToStaticMarkup(createElement(MyInfoLogoutSheet, { phase: 'request' }));
    const error = renderToStaticMarkup(createElement(MyInfoLogoutSheet, { phase: 'error' }));
    const checking = renderToStaticMarkup(createElement(MyInfoLogoutSheet, { phase: 'checking' }));

    expect(confirm).toContain('로그아웃할까요?');
    expect(confirm).toContain('저장한 장소는 그대로 보관됩니다.');
    expect(confirm).toContain('aria-modal="true"');
    expect(request).toContain('로그아웃하고 있어요');
    expect(request).toContain('로그아웃 중…');
    expect(error).toContain('연결을 확인해 주세요');
    expect(error).toContain('다시 시도');
    expect(checking).toContain('계정 상태를 확인하고 있어요');
    expect(checking).toContain('확인 중…');
    expect(viewSource).toContain("phase === 'request' || phase === 'checking'");
    expect(providerSource).toContain('runWebLogout(');
    expect(providerSource).toContain("state.phase !== 'error'");
    expect(providerSource).toContain('Date.now() < state.retryAt');
  });

  it('keeps the background inert while a modal logout surface owns interaction', () => {
    expect(screenSource).toContain('inert={confirmLogout || undefined}');
    expect(viewSource).toContain('aria-modal="true"');
    expect(viewSource).toContain('motion-reduce:animate-none');
  });
});
