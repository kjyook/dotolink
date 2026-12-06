import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
  type SavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

import { SavedPlaceWalkingRoutePanel } from './saved-place-walking-route-panel';

// Repository-fixed synthetic non-user fixture; never captured from runtime or a provider.
const CARD_ID = '20000000-0000-4000-8000-000000000239';

function requesting(): SavedPlaceWalkingRouteState {
  const acquiring = reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: CARD_ID,
  });
  return reduceSavedPlaceWalkingRouteState(acquiring, {
    type: 'ORIGIN_ACCEPTED',
    generation: acquiring.generation,
    origin: { longitude: 126.978, latitude: 37.5665 },
  });
}

function ready(durationSeconds = 1_020): SavedPlaceWalkingRouteState {
  const state = requesting();
  return reduceSavedPlaceWalkingRouteState(state, {
    type: 'REQUEST_SUCCEEDED',
    generation: state.generation,
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters: 1_450,
        durationSeconds,
        geometry: {
          type: 'LineString',
          coordinates: [
            [126.978, 37.5665],
            [127.01, 37.57],
          ],
        },
        provider: 'KAKAO_MAP',
        attribution: { displayText: '카카오맵 제공' },
      },
    },
  });
}

const callbacks = {
  onConfirmDisclosure: vi.fn(),
  onCancelDisclosure: vi.fn(),
  onRetry: vi.fn(),
  onClear: vi.fn(),
};

describe('saved-place walking-route Web presentation', () => {
  it('explains routing transfer, remote-map requests and retention before location access', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceWalkingRoutePanel
        {...callbacks}
        snapshot={{
          route: createInitialSavedPlaceWalkingRouteState(),
          disclosureOpen: true,
          disclosureStorageFailed: false,
        }}
      />,
    );

    expect(html).toContain('현재 위치와 선택한 장소 위치는 경로 계산을 위해');
    expect(html).toContain('PinPop 서버와 카카오맵에');
    expect(html).toContain('경로에 맞춰 바뀐 화면 영역의 지도 타일 등 리소스 요청');
    expect(html).toContain('지도 제공자가 받을 수 있습니다');
    expect(html).toContain('현재 위치나 경로를 새로 저장하지 않으며');
    expect(html).toContain('외부 제공자의 보관 정책');
    expect(html).toContain('aria-modal="true"');
  });

  it('shows distance, duration, readable attribution and explicit clear on success', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceWalkingRoutePanel
        {...callbacks}
        snapshot={{ route: ready(), disclosureOpen: false, disclosureStorageFailed: false }}
      />,
    );

    expect(html).toContain('1.5km');
    expect(html).toContain('약 17분');
    expect(html).toContain('카카오맵 제공');
    expect(html).toContain('길찾기 종료');
    expect(html).not.toContain('다시 시도');
  });

  it('preserves a valid zero-second route duration', () => {
    const html = renderToStaticMarkup(
      <SavedPlaceWalkingRoutePanel
        {...callbacks}
        snapshot={{ route: ready(0), disclosureOpen: false, disclosureStorageFailed: false }}
      />,
    );

    expect(html).toContain('약 0분');
    expect(html).not.toContain('약 1분');
  });

  it('does not offer retry for typed not-enabled and keeps a clear exit', () => {
    const state = requesting();
    const unavailable = reduceSavedPlaceWalkingRouteState(state, {
      type: 'FEATURE_PROBLEM',
      generation: state.generation,
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 503,
        code: 'WALKING_ROUTE_NOT_ENABLED',
        retryable: false,
      },
    });
    const html = renderToStaticMarkup(
      <SavedPlaceWalkingRoutePanel
        {...callbacks}
        snapshot={{ route: unavailable, disclosureOpen: false, disclosureStorageFailed: false }}
      />,
    );

    expect(html).toContain('현재 도보 길찾기를 사용할 수 없어요');
    expect(html).not.toContain('다시 시도');
    expect(html).toContain('길찾기 종료');
  });

  it.each([
    ['WALKING_ROUTE_PROVIDER_QUOTA_EXCEEDED', false, '현재 카카오맵 도보 길찾기를 사용할 수 없어요'],
    ['WALKING_ROUTE_RATE_LIMITED', true, '길찾기 요청이 많아요'],
  ] as const)('distinguishes %s in the visible 429 state', (code, retryable, message) => {
    const state = requesting();
    const failed = reduceSavedPlaceWalkingRouteState(state, {
      type: 'FEATURE_PROBLEM',
      generation: state.generation,
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 429,
        code,
        retryable,
      },
    });
    const html = renderToStaticMarkup(
      <SavedPlaceWalkingRoutePanel
        {...callbacks}
        snapshot={{ route: failed, disclosureOpen: false, disclosureStorageFailed: false }}
      />,
    );

    expect(html).toContain(message);
    expect(html).toContain('길찾기 종료');
    expect(html.includes('다시 시도')).toBe(retryable);
  });

  it('keeps the approved squirrel asset and route layer order in the map renderer', () => {
    const webAsset = readFileSync(
      new URL('./assets/pinpop-current-location-squirrel-painted-v1.png', import.meta.url),
    );
    expect(createHash('sha256').update(webAsset).digest('hex')).toBe(
      '2642b2ee9f9479539c3fdef3857864a45fd271f97aab6e89ee8d77e585658ccc',
    );

    const source = readFileSync(new URL('./local-map-canvas.tsx', import.meta.url), 'utf8');
    expect(source.indexOf('syncWalkingRoute();')).toBeLessThan(
      source.indexOf('const registerSavedLayers'),
    );
    expect(source).toContain('SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID');
    expect(source).toContain('SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID');
    expect(source).toMatch(/matchMedia\(\s*'\(prefers-reduced-motion: reduce\)',?\s*\)/);
    expect(source).not.toMatch(/data-(?:route|walking-route)-(?:card|origin|geometry)/);
  });
});
