import type { MentorDemoMapPinPresentation } from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

import {
  INITIAL_NATIVE_MENTOR_DEMO_MAP_SESSION,
  createNativeMentorDemoMapSession,
} from './mentor-demo-map-session';

const PINS: readonly MentorDemoMapPinPresentation[] = [
  {
    schemaVersion: 1,
    pinId: 'mentor-pin-a',
    displayName: '멘토 장소 A',
    origin: 'repository-synthetic',
    markerKind: 'platform-primitive',
    anchor: [126.978, 37.5665],
    thumbnailAssetId: 'mentor-demo-selected-acorn',
  },
  {
    schemaVersion: 1,
    pinId: 'mentor-pin-b',
    displayName: '멘토 장소 B',
    origin: 'repository-synthetic',
    markerKind: 'platform-primitive',
    anchor: [126.981, 37.565],
    thumbnailAssetId: 'mentor-demo-selected-acorn',
  },
];

describe('Native app-owned mentor map session', () => {
  it('keeps candidate selection and one-shot map return focus in memory', () => {
    const session = createNativeMentorDemoMapSession();
    const listener = vi.fn();
    const unsubscribe = session.subscribe(listener);
    const pin = PINS[0]!;

    expect(session.getSnapshot()).toBe(INITIAL_NATIVE_MENTOR_DEMO_MAP_SESSION);
    session.openCandidate(pin);
    expect(session.getSnapshot()).toEqual({
      selection: {
        kind: 'candidate',
        selectedPinId: pin.pinId,
        returnFocusPinId: pin.pinId,
      },
      selectedPin: pin,
    });

    session.returnToMap();
    expect(session.getSnapshot()).toEqual({
      selection: { kind: 'map', selectedPinId: pin.pinId, returnFocusPinId: pin.pinId },
      selectedPin: pin,
    });

    session.consumeReturnFocus();
    expect(session.getSnapshot()).toEqual({
      selection: { kind: 'map', selectedPinId: pin.pinId, returnFocusPinId: null },
      selectedPin: pin,
    });
    expect(listener).toHaveBeenCalledTimes(3);

    unsubscribe();
    session.openCandidate(PINS[1]!);
    expect(listener).toHaveBeenCalledTimes(3);
  });
});
