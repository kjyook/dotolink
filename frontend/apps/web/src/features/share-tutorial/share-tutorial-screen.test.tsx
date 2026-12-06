import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';

import { ShareTutorialScreen } from './share-tutorial-screen';

const source = readFileSync(new URL('./share-tutorial-screen.tsx', import.meta.url), 'utf8');

describe('Web share tutorial Native adapter', () => {
  it('starts at the current Native introduction without a business side effect', () => {
    const markup = renderToStaticMarkup(
      <ShareTutorialScreen onExit={vi.fn()} origin="POST_LOGIN" />,
    );

    expect(markup).toContain('DotoLink 공유 방법 연습');
    expect(markup).toContain('관심 있는 장소들을 DotoLink로 보내보세요');
    expect(markup).toContain('연습 시작하기');
    expect(markup).toContain('실제 앱으로 전송하거나 장소를 저장하지 않아요.');
    expect(markup).not.toContain('<script');
  });

  it('keeps all six Native stages local and uses the repository media and icons', () => {
    for (const stage of [
      'INTRODUCTION',
      'SOCIAL_CONTENT',
      'SOURCE_SHARE_SURFACE',
      'SIMULATED_CHOOSER',
      'RESULT_PREVIEW',
      'PRACTICE_COMPLETE',
    ]) {
      expect(source).toContain(`state.stage === '${stage}'`);
    }
    expect(source).toContain('/share-tutorial/icons');
    expect(source).toContain('/share-tutorial/social-background/');
    expect(source).toContain('/share-tutorial/result-assets/');
    expect(source).toContain('위아래로 스크롤해 장소 보기');
    expect(source).toContain('[scrollbar-width:none]');
    expect(source).not.toContain('scrollLeft');
    expect(source).not.toContain('snap-x snap-mandatory');
    expect(source).not.toContain('좌우로 넘겨 장소 보기');
    expect(source).not.toMatch(/\bfetch\s*\(|navigator\.share|localStorage|sessionStorage/);
  });
});
