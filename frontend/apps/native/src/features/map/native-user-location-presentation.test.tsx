import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', async () => await import('react-native-web'));
vi.mock('./map-home-svg', () => ({ MapHomeSvg: () => null }));

import { renderToStaticMarkup } from 'react-dom/server';

import {
  NativeUserLocationPresentation,
  nativeUserLocationStatusLabel,
  selectNativeUserLocationSolicitation,
} from './native-user-location-presentation';
import type { NativeUserLocationSnapshot } from './native-user-location-session';

function snapshot(phase: NativeUserLocationSnapshot['phase']): NativeUserLocationSnapshot {
  return {
    focusRequestId: 0,
    entryEpoch: 1,
    phase,
    permission: phase === 'visible' ? 'granted' : 'requestable',
    shouldMountUserLocation: phase === 'visible',
    shouldRenderSquirrel: phase === 'visible',
  };
}

describe('Native current-location presentation', () => {
  it('explains foreground-only, no-retention behavior before the explicit request CTA', () => {
    const presentation = selectNativeUserLocationSolicitation('entry-solicitation-visible');

    expect(presentation).toMatchObject({
      actionLabel: '위치 사용하기',
      dismissLabel: '지도 계속 보기',
    });
    expect(presentation?.message).toContain('지도를 보는 동안');
    expect(presentation?.message).toContain('저장하거나 전송하지 않아요');
  });

  it('routes settings-only states to Settings and keeps requestable denial non-looping', () => {
    expect(selectNativeUserLocationSolicitation('denied-settings-required')?.actionLabel).toBe(
      '설정 열기',
    );
    expect(selectNativeUserLocationSolicitation('restricted-settings-required')?.actionLabel).toBe(
      '설정 열기',
    );
    expect(selectNativeUserLocationSolicitation('denied-requestable')).toMatchObject({
      actionLabel: null,
      dismissLabel: '지도 계속 보기',
    });
  });

  it('keeps decorative art separate from an accessible status meaning', () => {
    const markup = renderToStaticMarkup(
      <NativeUserLocationPresentation
        snapshot={snapshot('visible')}
        onDismiss={() => undefined}
        onPrimaryAction={() => undefined}
      />,
    );

    expect(markup).not.toContain('user-location-solicitation');
    expect(markup).toContain('user-location-status');
    expect(markup).toContain('현재 위치를 확인했어요.');
    expect(markup).not.toContain('다람쥐로 표시됐어요');
    expect(nativeUserLocationStatusLabel('service-unavailable')).toContain('지도와 찜한 장소');
  });
});
