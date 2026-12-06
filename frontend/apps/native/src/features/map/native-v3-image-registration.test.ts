import { describe, expect, it, vi } from 'vitest';

import {
  canRevealNativeV3ProviderMap,
  createNativeV3ImageRegistrationGate,
  createNativeV3RegistrationId,
} from './native-v3-image-registration';
import { NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS } from './native-user-approved-theme-assets';
import canvasSource from './local-map-canvas.tsx?raw';

const REQUIRED_IMAGE_COUNT = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.length;

function createGate() {
  const handlers = { ready: vi.fn(), failed: vi.fn() };
  let current = true;
  const registrationId = createNativeV3RegistrationId(7)!;
  const gate = createNativeV3ImageRegistrationGate({
    registrationId,
    requestedImageCount: REQUIRED_IMAGE_COUNT,
    isCurrent: () => current,
    onReady: handlers.ready,
    onFailure: handlers.failed,
  });

  return { gate, handlers, registrationId, makeStale: () => (current = false) };
}

describe('Native V3 real-bitmap registration gate', () => {
  it('conceals provider attempts until the current registration ID is revealed', () => {
    expect(canRevealNativeV3ProviderMap(false, null, null)).toBe(true);
    expect(canRevealNativeV3ProviderMap(true, 'pinpop-v3-registration-7', null)).toBe(false);
    expect(
      canRevealNativeV3ProviderMap(true, 'pinpop-v3-registration-7', 'pinpop-v3-registration-7'),
    ).toBe(true);
    expect(
      canRevealNativeV3ProviderMap(true, 'pinpop-v3-registration-8', 'pinpop-v3-registration-7'),
    ).toBe(false);
  });

  it('keeps the mounted provider map opaque-covered and non-interactive before reveal', () => {
    expect(REQUIRED_IMAGE_COUNT).toBe(6);
    expect(NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS).toContain(
      'pinpop-v3-public-transit-subway-track-01',
    );
    expect(canvasSource).toContain('setRevealedRegistrationId(registrationId);');
    expect(canvasSource).toContain('!hasCompleteActiveImageBatch');
    expect(canvasSource).toContain("pointerEvents={providerMapRevealed ? 'auto' : 'none'}");
    expect(canvasSource).toContain('accessibilityElementsHidden={!providerMapRevealed}');
    expect(canvasSource).toContain('styles.concealedProviderMap');
    expect(canvasSource).toContain('testID="native-v3-provider-concealment"');
    expect(canvasSource).toContain('backgroundColor: nativeLightTokens.color.canvas');
  });

  it('reveals only after map load, matching acknowledgement and a later current render', () => {
    for (const order of [
      ['ack', 'render', 'load'],
      ['load', 'ack', 'render'],
    ] as const) {
      const { gate, handlers, registrationId } = createGate();

      for (const signal of order) {
        if (signal === 'load') gate.onMapLoaded();
        if (signal === 'render') gate.onMapFullyRendered();
        if (signal === 'ack') {
          gate.onNativeRegistration({
            registrationId,
            status: 'ready',
            requestedImageCount: REQUIRED_IMAGE_COUNT,
          });
        }
      }

      expect(handlers.ready).toHaveBeenCalledTimes(1);
      expect(handlers.failed).not.toHaveBeenCalled();
    }
  });

  it('does not reuse a render that happened before real-bitmap acknowledgement', () => {
    const { gate, handlers, registrationId } = createGate();

    gate.onMapLoaded();
    gate.onMapFullyRendered();
    gate.onNativeRegistration({
      registrationId,
      status: 'ready',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });

    expect(handlers.ready).not.toHaveBeenCalled();

    gate.onMapFullyRendered();
    expect(handlers.ready).toHaveBeenCalledTimes(1);
  });

  it('fails a matching native batch failure once', () => {
    const { gate, handlers, registrationId } = createGate();

    gate.onNativeRegistration({
      registrationId,
      status: 'failed',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    gate.onNativeRegistration({
      registrationId,
      status: 'ready',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    gate.onMapLoaded();
    gate.onMapFullyRendered();

    expect(handlers.failed).toHaveBeenCalledTimes(1);
    expect(handlers.ready).not.toHaveBeenCalled();
  });

  it('fails closed on duplicate terminal acknowledgements before reveal', () => {
    const { gate, handlers, registrationId } = createGate();

    gate.onMapLoaded();
    gate.onNativeRegistration({
      registrationId,
      status: 'ready',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    gate.onNativeRegistration({
      registrationId,
      status: 'ready',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    gate.onMapFullyRendered();

    expect(handlers.failed).toHaveBeenCalledTimes(1);
    expect(handlers.ready).not.toHaveBeenCalled();
  });

  it.each([
    {
      name: 'a mismatched registration ID',
      event: {
        registrationId: 'pinpop-v3-registration-wrong',
        status: 'ready',
        requestedImageCount: REQUIRED_IMAGE_COUNT,
      },
    },
    {
      name: 'a mismatched requested-image count',
      event: {
        registrationId: createNativeV3RegistrationId(7)!,
        status: 'ready',
        requestedImageCount: REQUIRED_IMAGE_COUNT - 1,
      },
    },
    {
      name: 'an invalid runtime status',
      event: {
        registrationId: createNativeV3RegistrationId(7)!,
        status: 'complete',
        requestedImageCount: REQUIRED_IMAGE_COUNT,
      },
    },
  ])('fails closed on $name', ({ event }) => {
    const { gate, handlers } = createGate();

    gate.onNativeRegistration(event);
    gate.onMapLoaded();
    gate.onMapFullyRendered();

    expect(handlers.failed).toHaveBeenCalledTimes(1);
    expect(handlers.ready).not.toHaveBeenCalled();
  });

  it('ignores only stale-revision and disposed callbacks', () => {
    const first = createGate();

    first.makeStale();
    first.gate.onNativeRegistration({
      registrationId: first.registrationId,
      status: 'ready',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    expect(first.handlers.ready).not.toHaveBeenCalled();
    expect(first.handlers.failed).not.toHaveBeenCalled();

    const second = createGate();
    second.gate.dispose();
    second.gate.onNativeRegistration({
      registrationId: second.registrationId,
      status: 'failed',
      requestedImageCount: REQUIRED_IMAGE_COUNT,
    });
    expect(second.handlers.failed).not.toHaveBeenCalled();
    expect(second.handlers.ready).not.toHaveBeenCalled();
  });

  it('creates only bounded non-secret revision identifiers', () => {
    expect(createNativeV3RegistrationId(0)).toBe('pinpop-v3-registration-0');
    expect(createNativeV3RegistrationId(-1)).toBeNull();
    expect(createNativeV3RegistrationId(Number.NaN)).toBeNull();
  });
});
