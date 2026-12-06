import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, afterAll, describe, expect, it, vi } from 'vitest';
vi.mock('expo-image', async () => {
  const { createElement } = await import('react');
  const { Image } = await import('react-native-web');
  return { Image: ({ contentFit, ...props }: any) => createElement(Image, {
    ...props, resizeMode: contentFit === 'contain' ? 'contain' : 'cover',
  }) };
});
const dimensions = vi.hoisted(() => ({ width: 390, height: 844, fontScale: 1 }));
vi.mock('react-native', async () => {
  const web = await import('react-native-web');
  const React = await import('react');
  const scale = (props: any) => {
    const style = web.StyleSheet.flatten(props.style) ?? {};
    return props.allowFontScaling === false
      ? style
      : {
          ...style,
          ...(typeof style.fontSize === 'number'
            ? { fontSize: style.fontSize * dimensions.fontScale }
            : {}),
          ...(typeof style.lineHeight === 'number'
            ? { lineHeight: style.lineHeight * dimensions.fontScale }
            : {}),
        };
  };
  return {
    ...web,
    Platform: { ...web.Platform, OS: 'ios' },
    Text: (props: any) => React.createElement(web.Text, { ...props, style: scale(props) }),
    TextInput: (props: any) =>
      React.createElement(web.TextInput, { ...props, style: scale(props) }),
    useWindowDimensions: () => ({ ...dimensions, height: dimensions.height, scale: 1 }),
    AccessibilityInfo: {
      announceForAccessibility: () => undefined,
      setAccessibilityFocus: () => undefined,
    },
    InteractionManager: { runAfterInteractions: () => ({ cancel: () => undefined }) },
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../components/ui', async () => ({ Text: (await import('../components/ui/text')).Text }));
const { createRequire } = require('node:module') as {
  createRequire(path: string): {
    resolve(path: string): string;
    cache: Record<string, { exports: unknown } | undefined>;
    extensions: Record<string, (module: { exports: unknown }, path: string) => void>;
  };
};
const assetRequire = createRequire(import.meta.url);
const fs = require('node:fs') as {
  readFileSync(path: string, encoding?: string): any;
  writeFileSync(path: string, data: string): void;
};
assetRequire.extensions['.png'] = (module, path) =>
  (module.exports = { uri: `data:image/png;base64,${fs.readFileSync(path).toString('base64')}` });
assetRequire.extensions['.svg'] = (module, path) =>
  (module.exports = {
    uri: `data:image/svg+xml;base64,${fs.readFileSync(path).toString('base64')}`,
  });
const web = await import('react-native-web');
assetRequire.cache[assetRequire.resolve('expo-image')] = {
  exports: {
    Image: ({ contentFit, ...props }: any) =>
      createElement(web.Image, {
        ...props,
        resizeMode: contentFit === 'contain' ? 'contain' : 'cover',
      }),
  },
};
assetRequire.cache[assetRequire.resolve('react-native-svg')] = {
  exports: {
    default: ({ children, ...props }: any) => createElement('svg', props, children),
    Svg: ({ children, ...props }: any) => createElement('svg', props, children),
    Path: (props: any) => createElement('path', props),
    Circle: (props: any) => createElement('circle', props),
    Polyline: (props: any) => createElement('polyline', props),
    SvgXml: ({ xml, width, height }: any) =>
      createElement('div', {
        style: { width, height, display: 'flex', flexShrink: 0 },
        dangerouslySetInnerHTML: {
          __html: xml.replace(/width="\d+" height="\d+"/u, `width="${width}" height="${height}"`),
        },
      }),
  },
};

// Native library gestures are covered by the adapter tests; this renderer checks
// production content geometry with the measured native container dimensions.
vi.mock('../components/layout/native-map-scrollables', async () => {
  const web = await import('react-native-web');
  return {
    NativeMapSheetList: web.FlatList,
    NativeMapSheetInput: web.TextInput,
    NativeMapSheetScrollView: web.ScrollView,
    NativeMapSheetHorizontalScrollView: web.ScrollView,
  };
});
import { SavedPlacePinSummary } from '../features/saved-place-card-detail/visit-stamp';
import { RecentPlacesDrawer } from '../features/map/recent-places-drawer';
import { mapSheetGeometry, androidMapSummaryGeometry } from '../components/layout/map-sheet-geometry';
import { NativeLocationVisitSession } from '../features/saved-place-card-detail/location-visit-controller';
import { buildSavedPlaceMapPreviewV2Collection } from '@pinpop/shared/saved-place-map-preview';
import { SavedPlaceCardDetailScreen } from '../features/saved-place-card-detail/saved-place-card-detail-screen';
import { projectNativeDetailPresentation } from '../features/saved-place-card-detail/native-detail-presentation';
import { mapOnlyDetailTestFixture } from '../features/saved-place-card-detail/map-first-detail-test-fixture';
import {
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  startSavedPlaceCardDetail,
} from '@pinpop/shared/saved-place-card-detail-client';
const collection = buildSavedPlaceMapPreviewV2Collection(
  Array.from({ length: 6 }, (_, i) => ({
    cardId: `10000000-0000-4000-8000-${String(i + 1).padStart(12, '0')}`,
    displayName: '길고 긴 장소 이름 카페 에르브',
    displayAddress: '서울 중구 종로',
    longitude: '126.978000000000000',
    latitude: '37.566500000000000',
    libraryCategory: 'CAFE' as const,
    displayCategoryLabel: '브런치카페',
    displayKeywords: ['브런치', '커피', '조용한'],
  })),
);
const noop = () => undefined;
let browser: any;
beforeAll(async () => {
  if (process.env.PINPOP_MAP_SHEET_LAYOUT === '1') {
    const { chromium } = require(
      process.cwd() + '/frontend/apps/web/node_modules/@playwright/test',
    ) as { chromium: any };
    browser = await chromium.launch({
      channel: 'chrome',
      headless: true,
      args: ['--allow-file-access-from-files'],
    });
  }
});
afterAll(async () => {
  await browser?.close();
});
describe('Android production summary geometry with measured compact controls', () => {
  it.each([320,390,430,844].flatMap(width => [1,2].flatMap(fontScale => [false,true].map(expanded =>
    [width, width === 844 ? 390 : width === 320 ? 568 : width === 390 ? 844 : 932, fontScale, expanded] as const))))(
    'keeps controls and scroll end clear at %sx%s font=%s expanded=%s', async (width, height, fontScale, expanded) => {
      Object.assign(dimensions, { width, height, fontScale });
      const content = createElement(SavedPlacePinSummary, { cardId: 'android-geometry',
        name: '아주 길고 긴 합성 장소 이름과 브런치 카페', category: '카페',
        address: '서울특별시 합성구 합성로 아주 긴 건물 이름과 상세 주소', keywords: ['브런치','조용한','공간'],
        session: null, active: true, nativeSheet: true, nativeSheetExpanded: expanded, bottomInset: 24,
        onExpand: noop, onDetail: noop, onWalking: noop, onClose: noop });
      const markup = renderToStaticMarkup(createElement(web.View, { testID: 'geometry-frame',
        style: { height: height - 44, width: '100%', position: 'relative' } }, content));
      expect(markup).toContain(expanded ? '전체 상세 보기' : 'aria-label="상세 보기"');
      if (!browser) return;
      const path = `/tmp/pinpop-android-summary-layout-${width}-${height}-${fontScale}-${expanded}.html`;
      fs.writeFileSync(path, `<!doctype html><html><meta charset="utf-8"><style>${web.StyleSheet.getSheet().textContent}html,body{margin:0;width:100%;height:100%}</style><body>${markup}</body></html>`);
      const page = await browser.newPage({ viewport: { width, height } });
      try {
        await page.goto('file://' + path);
        const measured = await page.evaluate(() => ({
          header: document.querySelector('[data-testid="map-summary-identity"]')!.getBoundingClientRect().height,
          footer: document.querySelector('[data-testid="map-summary-action-footer"]')!.getBoundingClientRect().height,
        }));
        const points = androidMapSummaryGeometry({ width, height, bottomInset: 24,
          minimumContentHeight: measured.header + measured.footer + 16 });
        expect(points[1]).toBeLessThanOrEqual(height - 16);
        const result = await page.evaluate(({ frameHeight, expanded, footerHeight }: { frameHeight: number; expanded: boolean; footerHeight: number }) => {
          const frame = document.querySelector('[data-testid="geometry-frame"]') as HTMLElement;
          frame.style.height = `${frameHeight}px`;
          const scroll = document.querySelector('[data-testid="map-summary-scroll"]') as HTMLElement;
          // Native onLayout supplies this measured reservation; component tests drive that callback.
          (scroll.firstElementChild as HTMLElement).style.paddingBottom = `${footerHeight + 16}px`;
          scroll.scrollTop = scroll.scrollHeight;
          const footer = document.querySelector('[data-testid="map-summary-action-footer"]')!.getBoundingClientRect();
          const close = document.querySelector('[aria-label="장소 요약 닫기"]')!.getBoundingClientRect();
          const last = document.querySelector(expanded ? '[data-testid="map-summary-expanded-body"]' : '[data-testid="map-summary-identity"]')!.getBoundingClientRect();
          const f = frame.getBoundingClientRect();
          return { left: f.left, right: f.right, bottom: f.bottom, footerBottom: footer.bottom, footerTop: footer.top,
            closeBottom: close.bottom, closeWidth: close.width, closeHeight: close.height, lastBottom: last.bottom };
        }, { frameHeight: points[expanded ? 1 : 0]! - 44, expanded, footerHeight: measured.footer });
        expect(result.left).toBe(0); expect(result.right).toBe(width);
        expect(result.footerBottom).toBeCloseTo(result.bottom);
        expect(result.closeWidth).toBeGreaterThanOrEqual(44); expect(result.closeHeight).toBeGreaterThanOrEqual(44);
        expect(result.closeBottom).toBeLessThanOrEqual(result.footerTop);
        expect(result.lastBottom).toBeLessThanOrEqual(result.footerTop + 1);
      } finally { await page.close(); }
    },
  );
});
describe('production map sheet content geometry (automatic Native Web renderer)', () => {
  it.each([
    [320, 568, 1],
    [390, 844, 1],
    [430, 932, 1],
    [844, 390, 1],
    [320, 568, 1.6],
    [390, 844, 1.6],
    [430, 932, 1.6],
    [844, 390, 1.6],
  ])('bounds content at %sx%s and fontScale %s', async (width, height, fontScale) => {
    Object.assign(dimensions, { width, height, fontScale });
    const footer = 90,
      geometry = mapSheetGeometry({
        height,
        width,
        bottomInset: 34,
        mapHeight: height - footer,
        footerHeight: footer,
        headerHeight: 62,
        topInset: height < 400 ? 0 : 59,
      });
    expect(geometry.list[0]! - footer).toBeCloseTo(Math.max(height * 0.1, 86));
    expect(geometry.list[1]).toBeLessThanOrEqual(height - (height < 400 ? 0 : 59) - 16);
    expect(geometry.summary[1]).toBeLessThanOrEqual(height - (height < 400 ? 0 : 59) - 16);
    expect(geometry.summary[1]).toBeGreaterThanOrEqual(
      Math.min(height * 0.65, height - (height < 400 ? 0 : 59) - 16),
    );
    const summary = createElement(SavedPlacePinSummary, {
      cardId: 'place',
      name: '아주 길고 긴 장소 이름 카페 에르브 그리고 브런치',
      category: '카페',
      address: '대구광역시 중구 종로 88 1층 아주 긴 주소와 건물 이름',
      keywords: ['브런치', '조용한', '커피'],
      session: null,
      active: true,
      nativeSheet: true,
      nativeSheetExpanded: true,
      bottomInset: 34,
      onDetail: noop,
      onWalking: noop,
      onClose: noop,
    });
    const list = createElement(RecentPlacesDrawer, {
      collection,
      expanded: true,
      mapTouching: false,
      onExpandedChange: noop,
      onSelect: noop,
      generation: 1,
      nativeSheet: true,
    });
    for (const [kind, content, frameHeight] of [
      ['summary', summary, geometry.summary[1]! - 24],
      ['list', list, geometry.list[1]! - footer - 24],
    ] as const) {
      const markup = renderToStaticMarkup(
        createElement(
          web.View,
          {
            testID: 'geometry-frame',
            style: {
              width: '100%',
              height: frameHeight,
              position: 'relative',
              backgroundColor: '#F7F3EC',
            },
          },
          content,
        ),
      );
      expect(markup).toContain(
        kind === 'summary' ? 'map-summary-action-footer' : 'recent-places-search',
      );
      if (kind === 'summary') {
        expect(markup).not.toContain('내가 저장한 장소');
        expect(markup).toContain('대표 이미지 없음');
      }
      if (!browser) continue;
      const sheet = web.StyleSheet.getSheet().textContent;
      const path = `/tmp/pinpop-map-sheet-layout-${kind}-${width}-${height}-${fontScale}.html`;
      fs.writeFileSync(
        path,
        `<!doctype html><html><meta charset="utf-8"><style>${sheet}html,body{margin:0;width:100%;height:100%;background:#F7F3EC}body>div{width:100%}</style><body>${markup}</body></html>`,
      );
      const page = await browser.newPage({ viewport: { width, height } });
      await page.goto('file://' + path);
      const result = await page.evaluate((kind: string) => {
        const frame = document
          .querySelector('[data-testid="geometry-frame"]')!
          .getBoundingClientRect();
        const footer = document.querySelector('[data-testid="map-summary-action-footer"]');
        const close = document.querySelector('[aria-label="장소 요약 닫기"]');
        const scroller = footer?.closest('[data-testid="map-compact-place-summary"]')
          ?.firstElementChild as HTMLElement | undefined;
        const f = footer?.getBoundingClientRect(),
          c = close?.getBoundingClientRect();
        if (scroller) scroller.scrollTop = scroller.scrollHeight;
        const children = scroller?.firstElementChild as HTMLElement | undefined;
        return {
          left: frame.left,
          right: frame.right,
          width: innerWidth,
          frameBottom: frame.bottom,
          footerBottom: f?.bottom,
          footerTop: f?.top,
          closeWidth: c?.width,
          closeHeight: c?.height,
          closeBottom: c?.bottom,
          paddingBottom: children ? parseFloat(getComputedStyle(children).paddingBottom) : 0,
          footerHeight: f?.height,
        };
      }, kind);
      expect(result.left).toBe(0);
      expect(result.right).toBe(width);
      if (kind === 'summary') {
        expect(result.footerBottom).toBeCloseTo(result.frameBottom);
        expect(result.closeWidth).toBeGreaterThanOrEqual(44);
        expect(result.closeHeight).toBeGreaterThanOrEqual(44);
        expect(result.closeBottom).toBeLessThanOrEqual(result.footerTop);
        // onLayout feeds the measured footer height on-device; SSR uses its initial
        // reserved height (84 + safe-area), which must already cover these actions.
        expect(result.paddingBottom).toBeGreaterThanOrEqual(result.footerHeight);
      }
      await page.close();
    }
  });
});

describe('ordinary summary photo and actions without body scrolling', () => {
  it.each([
    [390, 844, false, 3],
    [390, 844, true, 3],
    [402, 874, false, 3],
    [402, 874, true, 3],
    [430, 932, false, 3],
    [430, 932, true, 3],
    [402, 874, false, 1],
  ])(
    'fits at %sx%s with todayRecorded=%s and %s keywords',
    async (width, height, todayRecorded, keywordCount) => {
      Object.assign(dimensions, { width, height, fontScale: 1 });
      const geometry = mapSheetGeometry({
        height,
        width,
        bottomInset: 34,
        mapHeight: height - 100,
        footerHeight: 100,
        headerHeight: 62,
        topInset: 59,
      });
      const cardId = collection.orderedCardIds[0]!;
      const now = Date.parse('2026-10-22T10:00:00Z');
      const session = new NativeLocationVisitSession(1, {
        currentEpoch: () => 1,
        newKey: async () => cardId,
        read: async () => ({
          kind: 'success',
          value: {
            schemaVersion: 'pinpop-saved-place-visit-state.v2',
            executionStatus: todayRecorded ? 'VISITED' : 'PENDING',
            visitCount: todayRecorded ? 1 : 0,
            lastVisitedAt: todayRecorded ? '2026-10-22T09:00:00Z' : null,
            nextPlannedForDate: null,
            activePlan: null,
            visitDay: '2026-10-22',
            todayRecorded,
            nextEligibleAt: null,
            canRequestLocationVisit: !todayRecorded,
          },
        }),
        acquire: async () => ({ kind: 'failure', reason: 'app-off' }),
        request: async () => ({ kind: 'transport' }),
        settings: noop,
        changed: noop,
        now: () => now,
      });
      const record = session.forCard(cardId);
      record.activate(true);
      await record.refresh();
      const content = createElement(SavedPlacePinSummary, {
        cardId,
        name: '카페 에르브',
        category: '카페',
        address: '대구광역시 중구 종로 88 1층',
        keywords: ['브런치', '조용한', '커피'].slice(0, keywordCount),
        session,
        active: true,
        nativeSheet: true,
        nativeSheetExpanded: true,
        bottomInset: 34,
        onDetail: noop,
        onWalking: noop,
        onClose: noop,
        renderImages: ({ children }: any) =>
          children({
            images: [0, 1, 2].map((order) => ({
              id: `photo-${order}`,
              order,
              label: '장소 사진',
              width: 3,
              height: 2,
              url: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8WQAAAAASUVORK5CYII=',
            })),
          }),
      });
      const markup = renderToStaticMarkup(
        createElement(
          web.View,
          {
            testID: 'ordinary-frame',
            style: { width, height: geometry.summary[1]! - 24, position: 'relative' },
          },
          content,
        ),
      );
      expect(markup).toContain('place-image-indicator-2');
      expect(markup).toContain('visit-stamp-action');
      expect(markup.includes('✓ 오늘 방문 완료')).toBe(todayRecorded);
      session.dispose();
      if (!browser) return;
      const file = `/tmp/pinpop-map-sheet-ordinary-${width}.html`;
      fs.writeFileSync(
        file,
        `<!doctype html><html><style>${web.StyleSheet.getSheet().textContent}html,body{margin:0}</style><body>${markup}</body></html>`,
      );
      const page = await browser.newPage({ viewport: { width, height } });
      await page.goto('file://' + file);
      const naturalHeight = await page.evaluate(() => {
        const root = document.querySelector('[data-testid="map-compact-place-summary"]')!;
        return root.firstElementChild!.firstElementChild!.getBoundingClientRect().height;
      });
      const fitted = mapSheetGeometry({
        height,
        width,
        bottomInset: 34,
        mapHeight: height - 100,
        footerHeight: 100,
        headerHeight: 62,
        topInset: 59,
        summaryContentHeight: naturalHeight,
      });
      await page.evaluate((frameHeight: number) => {
        (document.querySelector('[data-testid="ordinary-frame"]') as HTMLElement).style.height =
          `${frameHeight}px`;
      }, fitted.summary[1]! - 24);
      const bounds = await page.evaluate(() => {
        const footer = document.querySelector('[data-testid="map-summary-action-footer"]')!;
        const scroll = footer.closest('[data-testid="map-compact-place-summary"]')!
          .firstElementChild as HTMLElement;
        // SSR has no native onLayout to size the horizontal slide. Measure the
        // production 3:2 frame rather than the undecoded image/zero-width slide.
        let photoFrame = document.querySelector('[aria-label^="장소 사진, 총 "]')!.parentElement!;
        while (getComputedStyle(photoFrame).aspectRatio === 'auto') photoFrame = photoFrame.parentElement!;
        const photo = photoFrame.getBoundingClientRect();
        const stamp = document.querySelector('[data-testid="visit-stamp-action"]')!;
        const stampBounds = stamp.getBoundingClientRect();
        return {
          scrollHeight: scroll.scrollHeight,
          clientHeight: scroll.clientHeight,
          photoBottom: photo.bottom,
          photoWidth: photo.width,
          photoHeight: photo.height,
          stampInsidePhoto: photoFrame.contains(stamp),
          stampInFooter: footer.contains(stamp),
          stampRightInset: photo.right - stampBounds.right,
          stampBottomInset: photo.bottom - stampBounds.bottom,
          stampWidth: stampBounds.width,
          stampHeight: stampBounds.height,
          footerTop: footer.getBoundingClientRect().top,
          pagerBottom: document
            .querySelector('[data-testid="place-image-indicators"]')!
            .getBoundingClientRect().bottom,
        };
      });
      expect(bounds.photoWidth / bounds.photoHeight).toBeCloseTo(1.5);
      expect(bounds.stampInsidePhoto).toBe(true);
      expect(bounds.stampInFooter).toBe(false);
      expect(bounds.stampRightInset).toBeCloseTo(8);
      expect(bounds.stampBottomInset).toBeCloseTo(6);
      expect(bounds.stampWidth).toBe(106);
      expect(bounds.stampHeight).toBe(92);
      expect(bounds.photoBottom).toBeLessThanOrEqual(bounds.footerTop - 8);
      expect(bounds.scrollHeight).toBeLessThanOrEqual(bounds.clientHeight + 1);
      expect(bounds.pagerBottom).toBeLessThanOrEqual(bounds.footerTop - 8);
      if (keywordCount === 1) expect(bounds.footerTop - bounds.pagerBottom).toBeLessThanOrEqual(32);
      await page.close();
    },
  );
});

describe('full detail footer after leaving the root map reservation', () => {
  it.each([
    [390, 844],
    [402, 874],
    [430, 932],
  ])('reaches the window bottom at %sx%s', async (width, height) => {
    Object.assign(dimensions, { width, height, fontScale: 1 });
    const response = mapOnlyDetailTestFixture();
    const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
      cardId: response.detail.card.id,
      principalEpoch: 7,
    });
    const state = completeSavedPlaceCardDetail(started.state, {
      fence: started.state.activeRequest!.fence,
      result: { kind: 'DETAIL_RESPONSE', response },
      completedAtEpochMs: Date.parse('2026-10-22T00:00:00Z'),
      presentation: { reduceMotion: true },
    }).state;
    const content = createElement(SavedPlaceCardDetailScreen, {
      state,
      details: projectNativeDetailPresentation(response),
      reduceMotion: true,
      onBack: noop,
      onRetry: noop,
      onAuthAction: noop,
      onToggle: noop,
      onPlaceholder: noop,
      onExternal: noop,
      onDirections: noop,
      auxiliaryActionsEnabled: true,
      favorite: { phase: 'ready', value: true, revision: 1 },
      onFavorite: noop,
      visit: { phase: 'ready', value: 0 },
      onVisitRetry: noop,
      onCopyAddress: () => true,
    });
    const markup = renderToStaticMarkup(
      createElement(web.View, { style: { height, width, paddingTop: 59 } }, content),
    );
    expect(markup).toContain('saved-place-detail-action-footer');
    if (!browser) return;
    const file = `/tmp/pinpop-map-detail-footer-${width}.html`;
    fs.writeFileSync(
      file,
      `<!doctype html><html><style>${web.StyleSheet.getSheet().textContent}html,body{margin:0}</style><body>${markup}</body></html>`,
    );
    const page = await browser.newPage({ viewport: { width, height } });
    await page.goto('file://' + file);
    const bounds = await page.evaluate(() => {
      const footer = document.querySelector('[data-testid="saved-place-detail-action-footer"]')!;
      return {
        bottom: footer.getBoundingClientRect().bottom,
        safe: parseFloat(getComputedStyle(footer).paddingBottom),
      };
    });
    expect(bounds.bottom).toBeCloseTo(height);
    expect(bounds.safe).toBe(34);
    await page.close();
  });
});
