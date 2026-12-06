import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
vi.mock('expo-image', async () => {
  const { createElement } = await import('react');
  const { Image } = await import('react-native-web');
  return { Image: ({ contentFit, ...props }: any) => createElement(Image, {
    ...props, resizeMode: contentFit === 'contain' ? 'contain' : contentFit === 'fill' ? 'stretch' : 'cover',
  }) };
});
const dimensions = vi.hoisted(() => ({ width: 390, fontScale: 1 }));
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
    useWindowDimensions: () => ({ ...dimensions, height: 844, scale: 1 }),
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
        resizeMode: contentFit === 'contain' ? 'contain' : contentFit === 'fill' ? 'stretch' : 'cover',
      }),
  },
};
assetRequire.cache[assetRequire.resolve('react-native-svg')] = {
  exports: {
    default: ({ children, ...props }: any) => createElement('svg', props, children),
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
import { MapSearchView } from '../features/map/map-search-view';
import {
  NativeMapSearchSession,
  type NativeMapSearchPort,
} from '../features/map/map-search-controller';
import {
  NativeLocationVisitSession,
  type LocationVisitPort,
} from '../features/saved-place-card-detail/location-visit-controller';
import { SavedPlacePinSummary } from '../features/saved-place-card-detail/visit-stamp';
import { SavedPlaceCardDetailScreen } from '../features/saved-place-card-detail/saved-place-card-detail-screen';
import { projectNativeDetailPresentation } from '../features/saved-place-card-detail/native-detail-presentation';
import { mapOnlyDetailTestFixture } from '../features/saved-place-card-detail/map-first-detail-test-fixture';
import {
  completeSavedPlaceCardDetail,
  createSavedPlaceCardDetailClientState,
  startSavedPlaceCardDetail,
} from '@pinpop/shared/saved-place-card-detail-client';
import { parseMapPlaceSearchResponse } from '@pinpop/shared/map-place-search';
const card = '00000000-0000-4000-8000-000000000001',
  now = Date.parse('2026-10-06T01:00:00Z');
const noop = () => undefined;
const visitState = {
  schemaVersion: 'pinpop-saved-place-visit-state.v2' as const,
  executionStatus: 'VISITED' as const,
  visitCount: 2,
  lastVisitedAt: '2026-10-05T01:00:00.000000Z',
  nextPlannedForDate: null,
  activePlan: null,
  visitDay: '2026-10-06',
  todayRecorded: false,
  nextEligibleAt: null,
  canRequestLocationVisit: true,
};
function capture(label: string, element: unknown) {
  const markup = renderToStaticMarkup(
    createElement(
      web.View,
      { style: { flex: 1, position: 'relative' } },
      element as import('react').ReactNode,
    ),
  );
  expect(markup).not.toContain('방문 도장 찍기</');
  const prefix = process.env.PINPOP_W3_LAYOUT_CAPTURE;
  if (prefix) {
    const sheet = web.StyleSheet.getSheet().textContent;
    fs.writeFileSync(
      `${prefix}-${label}-${dimensions.width}-${dimensions.fontScale}.html`,
      `<!doctype html><html lang="ko"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>${sheet} @font-face{font-family:KakaoOTFRegular;src:url("file://${process.cwd()}/frontend/apps/native/assets/fonts/KakaoOTFRegular.otf")}@font-face{font-family:KakaoOTFBold;src:url("file://${process.cwd()}/frontend/apps/native/assets/fonts/KakaoOTFBold.otf")}html,body{margin:0;width:100%;height:100%;background:#ECEFE8}body>div{height:100%;display:flex;flex-direction:column}</style><body>${markup}</body></html>`,
    );
  }
  return markup;
}
describe('production Native search and visit layout through the installed Native Web renderer', () => {
  it.each([
    [320, 1],
    [390, 1],
    [320, 1.6],
    [390, 1.6],
  ])(
    'renders actual components at %spx fontScale %s with safe area and keyboard-size viewport',
    async (width, scale) => {
      dimensions.width = width;
      dimensions.fontScale = scale;
      const response = parseMapPlaceSearchResponse({
        schemaVersion: 'pinpop-map-place-search.v1',
        searchId: card,
        status: 'FOUND',
        results: [
          {
            kind: 'KAKAO_PLACE',
            resultId: `map:${card}:place:123`,
            providerPlaceId: '123',
            placeName: '경북대학교 대구 캠퍼스 중앙도서관',
            categoryName: '교육,학문 > 대학교',
            addressName: '대구 북구 대학로80',
            roadAddressName: '대구 북구 대학로80',
            latitude: 35.8,
            longitude: 128.6,
            placeUrl: 'https://place.map.kakao.com/123',
            savedCardId: null,
          },
        ],
        selectionProof: 'opaque-proof',
        expiresAt: '2026-10-06T01:10:00Z',
      });
      const port: NativeMapSearchPort = {
        epoch: () => 1,
        now: () => now,
        key: async () => card,
        search: async () => ({ kind: 'success', value: response }),
        save: async () => ({ kind: 'transport' }),
        changed: noop,
      };
      const search = new NativeMapSearchSession(1, port);
      search.activate(true);
      const toolbarTrailing = createElement(web.View, { style: { flexDirection: 'row', gap: 8 } },
        ...['공지사항 열기', '알림 열기', '설정 열기'].map(label => createElement(web.Pressable,
          { key: label, accessibilityLabel: label, style: { width: 48, height: 48 } })));
      const idle = capture('home-idle', createElement(MapSearchView,
        { session: search, onOpenDetail: noop, hideIdleSearch: true, toolbarTrailing }));
      expect(idle).toContain('장소 검색 열기');
      expect(idle).toContain('공지사항 열기');
      expect(idle).not.toContain('map-search-input');
      search.input('경북대학교');
      await search.search();
      const dropdown = capture(
        'dropdown',
        createElement(MapSearchView, { session: search, onOpenDetail: noop }),
      );
      expect(dropdown).toContain('장소명이나 주소 검색');
      expect(dropdown).toContain('경북대학교 대구 캠퍼스 중앙도서관');
      const expanded = capture('home-expanded', createElement(MapSearchView,
        { session: search, onOpenDetail: noop, hideIdleSearch: true, toolbarTrailing }));
      expect(expanded).toContain('map-search-input');
      expect(expanded).toContain('장소 검색 취소');
      for (const label of ['도토링크', '공지사항 열기', '알림 열기', '설정 열기']) expect(expanded).not.toContain(label);
      search.select(response.results[0]!.resultId);
      capture('preview', createElement(MapSearchView, { session: search, onOpenDetail: noop }));
      const locationPort: LocationVisitPort = {
        currentEpoch: () => 1,
        newKey: async () => card,
        read: async () => ({ kind: 'success', value: visitState }),
        acquire: async () => ({ kind: 'failure', reason: 'app-off' }),
        request: async () => ({ kind: 'transport' }),
        settings: noop,
        changed: noop,
        now: () => now,
      };
      const session = new NativeLocationVisitSession(1, locationPort);
      const record = session.forCard(card);
      record.activate(true);
      await record.refresh();
      const summary = capture(
        'summary',
        createElement(SavedPlacePinSummary, {
          cardId: card,
          name: '성수 작은 숲 카페',
          category: '카페',
          address: '서울 성동구 연무장길40',
          session,
          active: true,
          onClose: noop,
          onDetail: noop,
          onWalking: noop,
        }),
      );
      expect(summary).toContain('내 발자국 2회');
      expect(summary).toContain('상세 보기');
      const parsedDetail = mapOnlyDetailTestFixture();
      if (parsedDetail.origin !== 'KAKAO_VERIFIED') throw new Error('Expected Kakao fixture');
      const responseDetail = {
        ...parsedDetail,
        detail: {
          ...parsedDetail.detail,
          place: {
            ...parsedDetail.detail.place,
            name: '성수 작은 숲 카페',
            address: {
              ...parsedDetail.detail.place.address,
              road: '서울 성동구 연무장길40',
              lot: '서울 성동구 성수동2가',
            },
          },
        },
      };
      const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(7), {
        cardId: responseDetail.detail.card.id,
        principalEpoch: 7,
      });
      const state = completeSavedPlaceCardDetail(started.state, {
        fence: started.state.activeRequest!.fence,
        result: { kind: 'DETAIL_RESPONSE', response: responseDetail },
        completedAtEpochMs: now,
        presentation: { reduceMotion: true },
      }).state;
      const detail = capture(
        'detail',
        createElement(SavedPlaceCardDetailScreen, {
          state,
          details: projectNativeDetailPresentation(responseDetail),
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
          visit: { phase: 'ready', value: 2 },
          onVisitRetry: noop,
          visitRecord: record.snapshot(),
          onRecordVisit: noop,
          onCopyAddress: () => true,
        }),
      );
      expect(detail).toContain('내 발자국');
      expect(detail).not.toContain('방문 도장 찍기');
      expect(detail).not.toContain('visit-stamp-action');
      expect(detail).toContain('원본 보기');
      search.dispose();
      session.dispose();
    },
  );
});
