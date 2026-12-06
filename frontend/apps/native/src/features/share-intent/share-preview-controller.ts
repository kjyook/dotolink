import type { PreviewEntrySnapshot, PreviewRequestCoordinator } from '../url-preview';
import type { ShareIntakeResult } from './share-intake';

// PP-108 R3a: 화면 진입 snapshot 계약은 url-preview가 소유합니다.
export type SharePreviewInitialSnapshot = PreviewEntrySnapshot;

export interface SharePreviewScreenSnapshot {
  readonly initial: SharePreviewInitialSnapshot;
  readonly revision: number;
}

export interface ColdInitialCapture {
  readonly coldToken: number;
  readonly generation: number;
  readonly lifecycleEpoch: number;
}

export interface ShareOutcomeLease {
  readonly coldToken?: number;
  readonly generation: number;
  readonly lifecycleEpoch: number;
}

export interface SharePreviewController {
  readonly requestCoordinator: PreviewRequestCoordinator;
  activate(): void;
  beginMatchingCold(capture: ColdInitialCapture): ShareOutcomeLease | null;
  beginMatchingWarm(): ShareOutcomeLease | null;
  captureColdInitial(): ColdInitialCapture;
  closePreview(): SharePreviewScreenSnapshot;
  dispose(): void;
  getCurrentSnapshot(): SharePreviewScreenSnapshot;
  invalidateColdInitial(): void;
  isColdInitialEligible(capture: ColdInitialCapture): boolean;
  openManualPreview(): SharePreviewScreenSnapshot;
  publishOutcome(lease: ShareOutcomeLease, outcome: ShareIntakeResult): boolean;
  releaseShareSnapshot(): SharePreviewScreenSnapshot;
  selectMap(): SharePreviewScreenSnapshot;
  subscribe(listener: (snapshot: SharePreviewScreenSnapshot) => void): () => void;
}

export function createSharePreviewController(
  requestCoordinator: PreviewRequestCoordinator,
): SharePreviewController {
  let active = true;
  let coldTokenSequence = 0;
  let currentColdToken: number | null = null;
  let generation = 0;
  let lifecycleEpoch = 1;
  let revision = 0;
  let snapshot: SharePreviewScreenSnapshot = {
    initial: { kind: 'MANUAL_EMPTY' },
    revision,
  };
  const listeners = new Set<(nextSnapshot: SharePreviewScreenSnapshot) => void>();

  const nextManualSnapshot = (): SharePreviewScreenSnapshot => {
    requestCoordinator.invalidate();
    revision += 1;
    snapshot = {
      initial: { kind: 'MANUAL_EMPTY' },
      revision,
    };
    return snapshot;
  };

  const invalidateColdInitial = () => {
    currentColdToken = null;
  };

  return {
    requestCoordinator,
    activate() {
      if (active) {
        return;
      }
      active = true;
      lifecycleEpoch += 1;
    },
    beginMatchingCold(capture) {
      if (
        !active ||
        currentColdToken !== capture.coldToken ||
        generation !== capture.generation ||
        lifecycleEpoch !== capture.lifecycleEpoch
      ) {
        return null;
      }

      generation += 1;
      return {
        coldToken: capture.coldToken,
        generation,
        lifecycleEpoch,
      };
    },
    beginMatchingWarm() {
      if (!active) {
        return null;
      }
      generation += 1;
      return {
        generation,
        lifecycleEpoch,
      };
    },
    captureColdInitial() {
      coldTokenSequence += 1;
      currentColdToken = coldTokenSequence;
      return {
        coldToken: coldTokenSequence,
        generation,
        lifecycleEpoch,
      };
    },
    closePreview() {
      invalidateColdInitial();
      return nextManualSnapshot();
    },
    dispose() {
      if (!active) {
        return;
      }
      active = false;
      invalidateColdInitial();
      generation += 1;
      lifecycleEpoch += 1;
      requestCoordinator.invalidate();
      listeners.clear();
    },
    getCurrentSnapshot() {
      return snapshot;
    },
    invalidateColdInitial,
    isColdInitialEligible(capture) {
      return (
        active &&
        currentColdToken === capture.coldToken &&
        generation === capture.generation &&
        lifecycleEpoch === capture.lifecycleEpoch
      );
    },
    openManualPreview() {
      invalidateColdInitial();
      return nextManualSnapshot();
    },
    publishOutcome(lease, outcome) {
      if (
        !active ||
        generation !== lease.generation ||
        lifecycleEpoch !== lease.lifecycleEpoch ||
        (lease.coldToken !== undefined && currentColdToken !== lease.coldToken)
      ) {
        return false;
      }

      requestCoordinator.invalidate();
      if (lease.coldToken !== undefined) {
        invalidateColdInitial();
      }
      revision += 1;
      snapshot = {
        initial:
          outcome.kind === 'ACCEPTED_URL'
            ? { kind: 'ACCEPTED_URL', url: outcome.url }
            : { kind: 'REJECTED', reason: outcome.reason },
        revision,
      };
      for (const listener of listeners) {
        listener(snapshot);
      }
      return true;
    },
    releaseShareSnapshot() {
      invalidateColdInitial();
      if (snapshot.initial.kind === 'MANUAL_EMPTY') {
        return snapshot;
      }
      snapshot = {
        initial: { kind: 'MANUAL_EMPTY' },
        revision,
      };
      return snapshot;
    },
    selectMap() {
      invalidateColdInitial();
      return nextManualSnapshot();
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
  };
}
