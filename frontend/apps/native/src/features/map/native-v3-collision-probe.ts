export type NativeV3CollisionProbeState =
  | {
      readonly kind: 'probing';
      readonly expectedIds: readonly string[];
      readonly confirmedMissingIds: readonly string[];
    }
  | { readonly kind: 'passed'; readonly expectedIds: readonly string[] }
  | { readonly kind: 'failed' };

export type NativeV3MissingImageAction = 'record-probe' | 'fail-active' | 'ignore';

export function createNativeV3CollisionProbe(
  expectedIds: readonly string[],
  allowedIds: readonly string[],
): NativeV3CollisionProbeState {
  const distinctIds = new Set(expectedIds);
  const allowedIdSet = new Set(allowedIds);

  if (
    expectedIds.length === 0 ||
    expectedIds.length !== allowedIds.length ||
    distinctIds.size !== expectedIds.length ||
    allowedIdSet.size !== allowedIds.length ||
    expectedIds.some((id) => !allowedIdSet.has(id))
  ) {
    return { kind: 'failed' };
  }

  return {
    kind: 'probing',
    expectedIds: Object.freeze([...expectedIds]),
    confirmedMissingIds: Object.freeze([]),
  };
}

/**
 * `Images.onImageMissing` is shared by the entire provider style. Only a miss
 * for an expected probe ID while the probe is active proves that V3 ID absent.
 * Unrelated provider misses and every event after the probe reaches a terminal
 * state must not change the V3 registry lifecycle. A provider-owned collision
 * emits no signal for that expected ID, leaving the attempt pending until its
 * existing bound closes to local fallback.
 */
export function recordNativeV3MissingImage(
  state: NativeV3CollisionProbeState,
  imageId: string,
): NativeV3CollisionProbeState {
  if (state.kind !== 'probing') {
    return state;
  }

  if (!state.expectedIds.includes(imageId)) {
    return state;
  }

  if (state.confirmedMissingIds.includes(imageId)) {
    return state;
  }

  const confirmedMissingIds = Object.freeze([...state.confirmedMissingIds, imageId]);

  return confirmedMissingIds.length === state.expectedIds.length
    ? { kind: 'passed', expectedIds: state.expectedIds }
    : { ...state, confirmedMissingIds };
}

/**
 * Routes a MapLibre missing-image callback by the Images batch that actually
 * owned the callback at React commit time. A probe callback keeps a null
 * mounted registration token even when a later queued state updater observes
 * `passed`, so it can never be mistaken for an active-batch failure. Active
 * callbacks must still match the current renderer registration before an
 * expected miss can close the provider attempt.
 */
export function classifyNativeV3MissingImage(
  mountedRegistrationId: string | null,
  currentRegistrationId: string | null,
  expectedIds: readonly string[],
  imageId: string,
): NativeV3MissingImageAction {
  if (currentRegistrationId == null) {
    return 'ignore';
  }

  if (mountedRegistrationId == null) {
    return 'record-probe';
  }

  if (mountedRegistrationId !== currentRegistrationId) {
    return 'ignore';
  }

  return expectedIds.includes(imageId) ? 'fail-active' : 'ignore';
}
