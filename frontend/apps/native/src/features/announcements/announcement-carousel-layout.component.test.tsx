import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
const dimensions = vi.hoisted(() => ({ width: 390, height: 844, fontScale: 1 }));
vi.mock('react-native', async () => {
  const web = await import('react-native-web');
  const React = await import('react');
  return { ...web, Platform: { ...web.Platform, OS: 'ios' },
    Modal: ({ children, visible }: any) => visible ? React.createElement(web.View, { style: { flex: 1 } }, children) : null,
    Text: (props: any) => {
      const style = web.StyleSheet.flatten(props.style) ?? {};
      return React.createElement(web.Text, { ...props, style: props.allowFontScaling === false ? style : { ...style,
        ...(typeof style.fontSize === 'number' ? { fontSize: style.fontSize * dimensions.fontScale } : {}),
        ...(typeof style.lineHeight === 'number' ? { lineHeight: style.lineHeight * dimensions.fontScale } : {}),
      } });
    },
    useWindowDimensions: () => ({ ...dimensions, scale: 1 }),
    AccessibilityInfo: { setAccessibilityFocus() {}, announceForAccessibility() {} },
  };
});
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }) }));
const { createRequire } = require('node:module') as { createRequire(path: string): any };
const fs = require('node:fs') as { readFileSync(path: string): any; writeFileSync(path: string, data: string): void };
const assetRequire = createRequire(import.meta.url);
const oldPng = assetRequire.extensions['.png'], svgPath = assetRequire.resolve('react-native-svg'), oldSvg = assetRequire.cache[svgPath];
assetRequire.extensions['.png'] = (module: any, path: string) => { module.exports = { uri: 'data:image/png;base64,' + fs.readFileSync(path).toString('base64') }; };
assetRequire.cache[svgPath] = { exports: { SvgXml: ({ xml, width, height }: any) => createElement('div', {
  style: { width, height, display: 'flex' }, dangerouslySetInnerHTML: { __html: xml.replace(/width="340" height="\d+"/, `width="${width}" height="${height}"`) },
}) } };
import { AnnouncementCarousel } from './announcement-carousel';
import { publicationKey } from './publication';
import { installDisplayLanguage } from '../../components/ui/localization';
import { commonEnglishCopy } from '../../components/ui/localization/common-copy.en';
import { englishCopy } from './copy.en';
import { resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
const web = await import('react-native-web');
let browser: any;
beforeAll(async () => {
  if (process.env.PINPOP_ANNOUNCEMENT_LAYOUT === '1') {
    const { chromium } = require(process.cwd() + '/frontend/apps/web/node_modules/@playwright/test') as { chromium: any };
    browser = await chromium.launch({ channel: 'chrome', headless: true, args: ['--allow-file-access-from-files'] });
  }
});
afterAll(async () => { await browser?.close();
  if (oldPng) assetRequire.extensions['.png'] = oldPng; else delete assetRequire.extensions['.png'];
  if (oldSvg) assetRequire.cache[svgPath] = oldSvg; else delete assetRequire.cache[svgPath];
});
const noop = () => {};
describe('production signboard geometry with Native dimensions, safe area and Kakao fonts', () => {
  it.each([320,390].flatMap(width => [1,2].flatMap(fontScale => [false,true].map(long => [width,fontScale,long] as const))))(
    'keeps readable paper and centered reachable controls at width=%s font=%s long=%s', async (width, fontScale, long) => {
      const height = width === 320 ? 568 : 844;
      Object.assign(dimensions, { width, height, fontScale });
      const date = '2026-10-29T00:00:00.000Z';
      const items = [3,2,1].map(n => ({ id: `72000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
        title: long ? '길고 긴 공지 제목도 읽을 수 있어요 '.repeat(7).slice(0,160) : '저장한 장소를\n더 쉽게 찾아보세요',
        category: 'UPDATE' as const, pinned: false, publishedAt: date, updatedAt: date }));
      const current = items[0]!;
      const snapshot = { phase: 'open' as const, visible: true, items, index: 0, confirming: false, confirmationError: false, contentErrors: {},
        details: { [publicationKey(current)]: { schemaVersion: 1 as const, ...current, body: long ? '읽기 좋은 긴 본문입니다. '.repeat(600).slice(0,9996) + '본문 끝' : '지도에서 모아둔 장소를 둘러보고,\n이번 주말에 갈 곳을 골라보세요.' } } };
      const markup = renderToStaticMarkup(createElement(web.View, { testID: 'layout-screen', style: { width, height } },
        createElement(AnnouncementCarousel, { snapshot, visible: true, reducedMotion: true, canAct: () => true,
          onSelect: noop, onConfirm: noop, onRetry: noop, onClose: noop, onModalDismissed: noop })));
      expect(markup).toContain('확인했어요'); expect(markup).toContain('업데이트'); expect(markup).toContain('<svg');
      if (!browser) return;
      const fonts = ['400', '700'].map(weight => `@font-face{font-family:"${resolveNativeKakaoOtfFamily('ios', weight as '400' | '700')}";src:url("file://${process.cwd()}/frontend/apps/native/assets/fonts/KakaoOTF${weight === '700' ? 'Bold' : 'Regular'}.otf");font-weight:${weight}}`).join('');
      const path = `/private/tmp/pinpop-announcement-layout-${width}-${fontScale}-${long}.html`;
      fs.writeFileSync(path, `<!doctype html><meta charset="utf-8"><style>${fonts}${web.StyleSheet.getSheet().textContent}html,body{margin:0;width:100%;height:100%}</style>${markup}`);
      const page = await browser.newPage({ viewport: { width, height } });
      try {
        await page.goto('file://' + path); await page.evaluate(() => document.fonts.ready);
        const result = await page.evaluate(() => {
          const get = (id: string) => document.querySelector(`[data-testid="${id}"]`) as HTMLElement;
          const rect = (element: Element) => { const r = element.getBoundingClientRect(); return { x:r.x,y:r.y,w:r.width,h:r.height,right:r.right,bottom:r.bottom }; };
          const outer = get('announcement-board-scroll');
          const board = rect(get('announcement-board')), close = rect(get('announcement-close'));
          const confirm = get('announcement-confirm'), chip = get('announcement-category');
          const center = (parent: HTMLElement) => {
            const box = parent.getBoundingClientRect(), text = parent.lastElementChild!.getBoundingClientRect();
            return { x: Math.abs(box.x + box.width/2 - text.x - text.width/2), y: Math.abs(box.y + box.height/2 - text.y - text.height/2) };
          };
          outer.scrollTop = outer.scrollHeight;
          const button = rect(confirm);
          const paper = get('announcement-body-scroll'); paper.scrollTop = paper.scrollHeight;
          const pane = paper.getBoundingClientRect(), last = paper.firstElementChild!.lastElementChild!.getBoundingClientRect();
          return { board, close, button, confirmCenter:center(confirm), chipCenter:center(chip),
            outerOverflow: outer.scrollHeight > outer.clientHeight,
            bodyOverflow: paper.scrollHeight > paper.clientHeight, lastBottom:last.bottom, paneBottom:pane.bottom,
            pageOverflow: document.documentElement.scrollWidth > window.innerWidth,
            dots: [...get('announcement-indicators').children].map(child => rect(child)),
          };
        });
        expect(result.board.x).toBeGreaterThanOrEqual(20); expect(result.board.right).toBeLessThanOrEqual(width - 20);
        expect(result.close.w).toBeGreaterThanOrEqual(44); expect(result.close.h).toBeGreaterThanOrEqual(44);
        expect(result.button.h).toBeGreaterThanOrEqual(48); expect(result.button.y).toBeGreaterThanOrEqual(59);
        expect(result.button.bottom).toBeLessThanOrEqual(height - 34);
        expect(result.confirmCenter.x).toBeLessThan(1.1); expect(result.confirmCenter.y).toBeLessThan(1.1);
        expect(result.chipCenter.x).toBeLessThan(1.1); expect(result.chipCenter.y).toBeLessThan(1.1);
        expect(result.pageOverflow).toBe(false);
        expect(result.dots.map((r: any) => [r.w,r.h])).toEqual([[24,6],[6,6],[6,6]]);
        expect(result.dots[1].x-result.dots[0].right).toBe(8);
        if (long) { expect(result.bodyOverflow).toBe(true); expect(result.lastBottom).toBeLessThanOrEqual(result.paneBottom); }
        if (width === 390 && fontScale === 1 && !long) await page.screenshot({ path: '/private/tmp/pinpop-announcement-native-preview.png' });
      } finally { await page.close(); }
    });
});

describe('announcement carousel and the display language', () => {
  it('translates the carousel copy and keeps the announcement title and body as written', () => {
    Object.assign(dimensions, { width: 390, height: 844, fontScale: 1 });
    const date = '2026-10-29T00:00:00.000Z';
    // 공지 제목과 본문은 운영 콘텐츠다. 다른 화면의 UI 문구와 같은 값이어도 번역하지 않는다.
    const item = { id: '72000000-0000-4000-8000-000000000001', title: '카페', category: 'UPDATE' as const, pinned: false, publishedAt: date, updatedAt: date };
    const snapshot = { phase: 'open' as const, visible: true, items: [item], index: 0, confirming: false, confirmationError: false, contentErrors: {},
      details: { [publicationKey(item)]: { schemaVersion: 1 as const, ...item, body: '설정 닫기' } } };
    const render = () => renderToStaticMarkup(createElement(AnnouncementCarousel, { snapshot, visible: true, reducedMotion: true, canAct: () => true,
      onSelect: noop, onConfirm: noop, onRetry: noop, onClose: noop, onModalDismissed: noop }));
    const korean = render();
    expect(korean).toContain('도토링크 소식'); expect(korean).toContain('aria-label="카페. 업데이트. 발행일 2026-10-29."');
    installDisplayLanguage('en', [commonEnglishCopy, englishCopy]);
    try {
      const english = render();
      for (const copy of ['Dotolink news', 'See what&#x27;s new', 'Update', 'Got it', 'aria-label="Close announcement"',
        'aria-label="카페. Update. Published 2026-10-29."'])
        expect(english).toContain(copy);
      expect(english).toContain('>카페<'); expect(english).toContain('>설정 닫기<');
      expect(english).not.toContain('Cafe'); expect(english).not.toContain('Close 설정');
      const withoutContent = english.replaceAll('카페', '').replaceAll('설정 닫기', '').replace(/<svg[\s\S]*?<\/svg>/g, '');
      expect(withoutContent).not.toMatch(/[가-힣]/);
    } finally { installDisplayLanguage('ko'); }
  });
});
