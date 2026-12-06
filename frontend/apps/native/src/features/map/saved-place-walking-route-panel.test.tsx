import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    AccessibilityInfo: { setAccessibilityFocus: vi.fn() },
    findNodeHandle: () => 1,
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, right: 0, bottom: 34, left: 0 }),
}));
vi.mock('../../components/ui', () => ({
  Text: ({ children, ...props }: { readonly children?: unknown }) =>
    createElement('span', props, children as never),
}));

import {
  NativeSavedPlaceWalkingRoutePanel,
  nativeWalkingRouteAccessibilityLabel,
} from './saved-place-walking-route-panel';

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_CARD_ID = '10000000-0000-4000-8000-000000000241';
const callbacks = {
  onConfirmDisclosure: vi.fn(),
  onCancelDisclosure: vi.fn(),
  onRetry: vi.fn(),
  onClear: vi.fn(),
};

function routeRequesting() {
  const started = reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: SYNTHETIC_NON_USER_CARD_ID,
  });
  return reduceSavedPlaceWalkingRouteState(started, {
    type: 'ORIGIN_ACCEPTED',
    generation: started.generation,
    origin: { longitude: 126.978, latitude: 37.5665 },
  });
}

function markup(snapshot: Parameters<typeof NativeSavedPlaceWalkingRoutePanel>[0]['snapshot']) {
  return renderToStaticMarkup(
    <NativeSavedPlaceWalkingRoutePanel snapshot={snapshot} {...callbacks} />,
  );
}

describe('Native saved-place walking-route UI', () => {
  it('renders the first-use transfer/non-retention disclosure as an accessible modal', () => {
    const html = markup({
      route: createInitialSavedPlaceWalkingRouteState(),
      disclosureOpen: true,
      disclosureStorageFailed: false,
    });
    expect(html).toContain('현재 위치와 선택한 장소 위치');
    expect(html).toContain('지도 타일 등 리소스 요청');
    expect(html).toContain('새로 저장하지 않으며');
    expect(html).toContain('외부 제공자의 보관 정책');
    expect(html).toContain('도토링크 서버와 카카오맵에');
    expect(html).toContain('확인하고 계속');
    expect(html).toContain('취소');
  });

  it('shows distance, time, attribution and explicit clear for a ready route', () => {
    const requesting = routeRequesting();
    const route = reduceSavedPlaceWalkingRouteState(requesting, {
      type: 'REQUEST_SUCCEEDED',
      generation: requesting.generation,
      response: {
        schemaVersion: 'pinpop-saved-place-walking-route.v2',
        route: {
          mode: 'WALK',
          distanceMeters: 1_420,
          durationSeconds: 1_020,
          geometry: {
            type: 'LineString',
            coordinates: [
              [126.978, 37.5665],
              [126.984, 37.571],
            ],
          },
          provider: 'KAKAO_MAP',
          attribution: { displayText: '카카오맵 제공' },
        },
      },
    });
    const html = markup({ route, disclosureOpen: false, disclosureStorageFailed: false });
    expect(html).toContain('1.4km');
    expect(html).toContain('약 17분');
    expect(html).toContain('카카오맵 제공');
    expect(html).toContain('길찾기 종료');
    expect(nativeWalkingRouteAccessibilityLabel(route)).toBe(
      '도보 경로. 1.4km. 약 17분. 카카오맵 제공',
    );
    expect(html).toContain('aria-label="도보 경로. 1.4km. 약 17분. 카카오맵 제공"');
    expect(html).toContain('aria-label="길찾기 종료"');
  });

  it('does not offer retry for not-enabled unavailable', () => {
    const requesting = routeRequesting();
    const route = reduceSavedPlaceWalkingRouteState(requesting, {
      type: 'FEATURE_PROBLEM',
      generation: requesting.generation,
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 503,
        code: 'WALKING_ROUTE_NOT_ENABLED',
        retryable: false,
      },
    });
    const html = markup({ route, disclosureOpen: false, disclosureStorageFailed: false });
    expect(html).toContain('현재 도보 길찾기를 사용할 수 없어요');
    expect(html).not.toContain('다시 시도');
    expect(html).toContain('길찾기 종료');
  });

  it.each([
    ['WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED', false, '현재 카카오맵 도보 길찾기를 사용할 수 없어요'],
    ['WALKING_ROUTE_RATE_LIMITED', true, '길찾기 요청이 많아요'],
  ] as const)('distinguishes %s in the accessible 429 state', (code, retryable, message) => {
    const requesting = routeRequesting();
    const route = reduceSavedPlaceWalkingRouteState(requesting, {
      type: 'FEATURE_PROBLEM',
      generation: requesting.generation,
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 429,
        code,
        retryable,
      },
    });
    const html = markup({ route, disclosureOpen: false, disclosureStorageFailed: false });

    expect(html).toContain(message);
    expect(nativeWalkingRouteAccessibilityLabel(route)).toContain(message);
    expect(html).toContain('길찾기 종료');
    expect(html.includes('다시 시도')).toBe(retryable);
  });

  it('does not describe an unexpected route request failure as a location failure', () => {
    const requesting = routeRequesting();
    const route = reduceSavedPlaceWalkingRouteState(requesting, {
      type: 'LOCAL_FAILED',
      generation: requesting.generation,
      reason: 'INVALID_RESPONSE',
      retryable: false,
    });
    const html = markup({ route, disclosureOpen: false, disclosureStorageFailed: false });

    expect(html).toContain('경로 정보를 안전하게 확인하지 못했어요');
    expect(html).not.toContain('현재 위치를 확인하지 못했어요');
    expect(html).not.toContain('다시 시도');
  });
});
