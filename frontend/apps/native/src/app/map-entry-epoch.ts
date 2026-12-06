import {
  AccessibilityInfo,
  AppState,
  findNodeHandle,
  InteractionManager,
  type View,
} from 'react-native';

export interface MapEntryEpochState {
  readonly active: boolean;
  readonly epoch: number;
}

/**
 * Tracks logical map entries independently from MapLibre renderer identity.
 * A false -> true product-map transition is a new entry. Re-renders while the
 * same route stays active return the same object and therefore cannot reopen
 * the permission solicitation.
 */
export function advanceMapEntryEpoch(
  current: MapEntryEpochState,
  active: boolean,
): MapEntryEpochState {
  if (current.active === active) return current;

  return Object.freeze({
    active,
    epoch: active ? current.epoch + 1 : current.epoch,
  });
}

export function createMapEntryEpochState(): MapEntryEpochState {
  return Object.freeze({ active: false, epoch: 0 });
}

export interface MapEntryEpochCoordinator {
  /** Pure projection for the render that may still be aborted. */
  readonly preview: (active: boolean) => MapEntryEpochState;
  /** Called only after React commits the rendered route state. */
  readonly commit: (active: boolean) => MapEntryEpochState;
  readonly current: () => MapEntryEpochState;
}

export function createMapEntryEpochCoordinator(): MapEntryEpochCoordinator {
  let committed = createMapEntryEpochState();

  return Object.freeze({
    preview: (active: boolean) => advanceMapEntryEpoch(committed, active),
    commit: (active: boolean) => {
      committed = advanceMapEntryEpoch(committed, active);
      return committed;
    },
    current: () => committed,
  });
}

/** The first actual presentation arms this root. Covers/resume never become route entries. */
export function createMapHomeEntryEpochCoordinator() {
  let committed = createMapEntryEpochState();
  let presented = false;
  const invalidations = new Set<() => void>();
  const project = (selected: boolean, visible: boolean) =>
    advanceMapEntryEpoch(committed, selected && (presented || visible));
  return Object.freeze({
    preview: project,
    commit: (selected: boolean, visible: boolean) => {
      const next = project(selected, visible);
      if (selected && visible) presented = true;
      committed = next;
      return committed;
    },
    current: () => committed,
    invalidate: () => invalidations.forEach((listener) => listener()),
    subscribeInvalidation: (listener: () => void) => {
      invalidations.add(listener);
      return () => {
        invalidations.delete(listener);
      };
    },
  });
}

/** Accessibility restoration is best-effort and never owns Settings navigation. */
export function deferNativeSettingsReturnFocus(target: () => View | null): void {
  try {
    InteractionManager.runAfterInteractions(() => {
      // This runs after the scheduling call has returned, so it needs its own
      // boundary for a detached view or an unavailable native accessibility API.
      try {
        if (AppState.currentState !== 'active') return;
        const view = target();
        if (view === null) return;
        const handle = findNodeHandle(view);
        if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
      } catch {
        // Keep the completed Back navigation; do not retry a stale focus target.
      }
    });
  } catch {
    // A missing/failed scheduler must not turn Back into a fatal native action.
  }
}
