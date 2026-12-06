import type { MentorDemoMapPinPresentation, MentorDemoMapSelectionState } from '@pinpop/shared';

export interface NativeMentorDemoMapSessionSnapshot {
  readonly selection: MentorDemoMapSelectionState;
  readonly selectedPin: MentorDemoMapPinPresentation | null;
}

export interface NativeMentorDemoMapSession {
  readonly getSnapshot: () => NativeMentorDemoMapSessionSnapshot;
  readonly subscribe: (listener: () => void) => () => void;
  readonly openCandidate: (pin: MentorDemoMapPinPresentation) => void;
  readonly returnToMap: () => void;
  readonly consumeReturnFocus: () => void;
}

export const INITIAL_NATIVE_MENTOR_DEMO_MAP_SESSION: NativeMentorDemoMapSessionSnapshot = {
  selection: { kind: 'map', selectedPinId: null, returnFocusPinId: null },
  selectedPin: null,
};

/** Creates the app-owned, memory-only selection bridge between two feature screens. */
export function createNativeMentorDemoMapSession(): NativeMentorDemoMapSession {
  let snapshot = INITIAL_NATIVE_MENTOR_DEMO_MAP_SESSION;
  const listeners = new Set<() => void>();

  const publish = (next: NativeMentorDemoMapSessionSnapshot) => {
    snapshot = next;
    for (const listener of listeners) listener();
  };

  return {
    getSnapshot: () => snapshot,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    openCandidate: (pin) => {
      publish({
        selection: {
          kind: 'candidate',
          selectedPinId: pin.pinId,
          returnFocusPinId: pin.pinId,
        },
        selectedPin: pin,
      });
    },
    returnToMap: () => {
      if (snapshot.selection.kind !== 'candidate' || snapshot.selectedPin === null) return;
      publish({
        selection: {
          kind: 'map',
          selectedPinId: snapshot.selection.selectedPinId,
          returnFocusPinId: snapshot.selection.returnFocusPinId,
        },
        selectedPin: snapshot.selectedPin,
      });
    },
    consumeReturnFocus: () => {
      if (snapshot.selection.kind !== 'map' || snapshot.selection.returnFocusPinId === null) return;
      publish({
        ...snapshot,
        selection: { ...snapshot.selection, returnFocusPinId: null },
      });
    },
  };
}

export const nativeMentorDemoMapSession = createNativeMentorDemoMapSession();
